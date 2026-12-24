#!/usr/bin/env bash
# Unattended fixed-seed flyby that checks Supernova's stored light or records a JFR profile.
#
# Usage: scripts/light-flyby.sh verify <scene> [extra gradle args...]
#        scripts/light-flyby.sh jfr <out.jfr> [extra gradle args...]
#   scene       - a name under scripts/scenes/ (without .txt) or a path to a scene file
#   FLYBY_SEED  - world seed (default: the jungle seed in make-flyby-world.py)
#   KEEP_WORLD=1 - reuse run/client/saves/SupernovaFlyby instead of recreating it

set -euo pipefail

usage() {
    echo "usage: light-flyby.sh verify <scene> | jfr <out.jfr> [extra gradle args...]" >&2
    exit 2
}

die() {
    echo "error: $*" >&2
    exit 1
}

[ $# -ge 2 ] || usage
MODE="$1"
TARGET="$2"
shift 2

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUN="$ROOT/run/client"
LOG="$RUN/logs/fml-client-latest.log"
WORLD_DIR="$RUN/saves/SupernovaFlyby"

EXPECTED_CLIENT=0
EXPECTED_SERVER=0
JFR_OUT=""
case "$MODE" in
    verify)
        case "$TARGET" in
            */* | *.txt) SCENE="$TARGET" ;;
            *) SCENE="$ROOT/scripts/scenes/$TARGET.txt" ;;
        esac
        [ -f "$SCENE" ] || die "scene file not found: $SCENE"
        SCENE="$(cd "$(dirname "$SCENE")" && pwd)/$(basename "$SCENE")"
        LABEL="$(basename "$SCENE" .txt)"
        EXPECTED_CLIENT="$(awk '!/^[[:space:]]*#/ && /csupernova verify/ { n++ } END { print n + 0 }' "$SCENE")"
        EXPECTED_SERVER="$(awk '!/^[[:space:]]*#/ && /supernova verify/ && !/csupernova verify/ { n++ } END { print n + 0 }' "$SCENE")"
        MODE_ARGS=(-Dangelica.flyby.route=static -Dangelica.flyby.warmupTicks=150 -Dangelica.flyby.length=400
            -Dangelica.flyby.screenshots=2 -Dangelica.flyby.commands="$SCENE")
        if [ "$LABEL" = entity ]; then
            MODE_ARGS+=(-Dangelica.flyby.timeOfDay=18000)
        elif [ "$LABEL" = trees ]; then
            # The default 2 blocks up is inside a jungle tree.
            MODE_ARGS+=(-Dangelica.flyby.hover=45 -Dangelica.flyby.pitch=50)
        fi
        ;;
    jfr)
        [ -d "$(dirname "$TARGET")" ] || die "directory for $TARGET does not exist"
        JFR_OUT="$(cd "$(dirname "$TARGET")" && pwd)/$(basename "$TARGET")"
        [ ! -e "$JFR_OUT" ] || die "$JFR_OUT already exists; refusing to overwrite a capture"
        LABEL=jfr
        MODE_ARGS=(-Dangelica.flyby.route=straight -Dangelica.flyby.warmupTicks=400 -Dangelica.flyby.length=512
            -Dangelica.flyby.screenshots=4 -Dangelica.flyby.jfr=true -Dangelica.profile.output="$JFR_OUT")
        ;;
    *) usage ;;
esac

if [ "${KEEP_WORLD:-}" = 1 ]; then
    [ -f "$WORLD_DIR/level.dat" ] || die "KEEP_WORLD=1 but there is no world at $WORLD_DIR"
else
    python3 "$ROOT/scripts/make-flyby-world.py" "$RUN/saves" ${FLYBY_SEED:+"$FLYBY_SEED"}
fi

crash_list() {
    if [ -d "$RUN/crash-reports" ]; then
        ls -1 "$RUN/crash-reports"
    fi
}

CRASHES_BEFORE="$(crash_list)"
rm -f "$LOG" "$RUN"/screenshots/flyby-shot-*.png

cd "$ROOT"
GRADLE_STATUS=0
./gradlew runClient25 --console=plain \
    -DquickPlaySingleplayer=SupernovaFlyby \
    -Dfml.queryResult=confirm \
    -Dangelica.sdlgpu.enable=false \
    -Dangelica.tracy=false \
    -Dangelica.flyby.exitWhenDone=true \
    -Dangelica.flyby.biome=Jungle \
    "${MODE_ARGS[@]}" \
    "$@" || GRADLE_STATUS=$?

OUT_DIR="$RUN/light-flyby/$LABEL-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$OUT_DIR"
for file in "$LOG" "$RUN"/screenshots/flyby-shot-*.png; do
    if [ -f "$file" ]; then
        cp "$file" "$OUT_DIR"
    fi
done

FAILURES=()
if [ "$GRADLE_STATUS" != 0 ]; then
    FAILURES+=("gradle exited with status $GRADLE_STATUS")
fi

if [ -f "$LOG" ]; then
    grep -a 'Supernova verify' "$LOG" || true
    # Chat and the flyby command sender echo each result into the same log.
    results() {
        awk -v side="side=$1 " '!/\[CHAT\]/ && !/Angelica\/Flyby/ && /Supernova verify (PASS|FAIL) / && index($0, side) { n++ } END { print n + 0 }' "$LOG"
    }
    CLIENT="$(results client)"
    SERVER="$(results server)"
    if ! grep -aq 'Flyby complete, shutting down\.' "$LOG"; then
        FAILURES+=("the run never logged 'Flyby complete, shutting down.'")
    fi
    if grep -aq "Flyby: biome '.*' not found within" "$LOG"; then
        FAILURES+=("the seed has no such biome near 0,0, so the flight ran at a random spawn position")
    fi
    if grep -aqE 'Error processing (Sky|Block) task|engine: chunk .* giving up|Timed out waiting for light work' "$LOG"; then
        FAILURES+=("the light engine reported errors")
    fi
    if grep -aq 'flyby scene command did not execute' "$LOG"; then
        FAILURES+=("a scene command did not run")
    fi
    if grep -aq 'Supernova verify FAIL' "$LOG"; then
        FAILURES+=("a verify check failed")
    fi
    if [ "$CLIENT" -lt "$EXPECTED_CLIENT" ] || [ "$SERVER" -lt "$EXPECTED_SERVER" ]; then
        FAILURES+=("expected $EXPECTED_CLIENT client and $EXPECTED_SERVER server results, found $CLIENT and $SERVER")
    fi
else
    FAILURES+=("the run wrote no log at $LOG")
fi

NEW_CRASHES="$(comm -13 <(printf '%s\n' "$CRASHES_BEFORE" | sort) <(crash_list | sort))"
if [ -n "$NEW_CRASHES" ]; then
    FAILURES+=("new crash report in $RUN/crash-reports: $(echo $NEW_CRASHES)")
fi

if [ -n "$JFR_OUT" ] && [ ! -s "$JFR_OUT" ]; then
    FAILURES+=("$JFR_OUT is missing or empty")
fi

echo "==> log and screenshots: $OUT_DIR"
if [ ${#FAILURES[@]} -gt 0 ]; then
    printf 'FAILED: %s\n' "${FAILURES[@]}" >&2
    exit 1
fi
echo "==> OK"
