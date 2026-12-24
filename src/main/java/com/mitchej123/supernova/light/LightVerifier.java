package com.mitchej123.supernova.light;

import com.google.common.util.concurrent.SettableFuture;
import com.gtnewhorizon.gtnhlib.util.ServerThreadUtil;
import com.mitchej123.supernova.Supernova;
import com.mitchej123.supernova.util.WorldUtil;
import net.minecraft.block.Block;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ForkJoinPool;

public final class LightVerifier {

    private static final int SKY = 0;
    private static final int BLOCK = 1;
    private static final String[] LANE_NAMES = { "sky", "block" };
    private static final int CHANNELS = 3;
    private static final int PLANES = LANE_NAMES.length * CHANNELS;
    private static final int EXAMPLES_PER_KIND = 5;
    private static final int MAX_CHANGED_LOGGED = 50;
    private static final int MAX_CHANGED = 1000;

    private static final byte[] ZERO = new byte[SWMRNibbleArray.ARRAY_SIZE];
    private static final byte[] FULL = new byte[SWMRNibbleArray.ARRAY_SIZE];

    static {
        Arrays.fill(FULL, (byte) 0xFF);
    }

    private final World world;
    private final WorldLightManager manager;
    private final ICommandSender sender;
    private final int centerX;
    private final int centerZ;
    private final int radius;
    private final List<Target> targets = new ArrayList<>();

    private final WrongCells[] bright = { new WrongCells(), new WrongCells() };
    private final WrongCells[] dark = { new WrongCells(), new WrongCells() };
    private final WrongCells[] nearChange = { new WrongCells(), new WrongCells() };
    /** Since the stored light was copied, as x, y, z, old block id, new block id. */
    private final List<int[]> changedBlocks = new ArrayList<>();
    private int unstable;
    private int compared;
    private int skipped;
    private long stepStart;
    private long longestStepNs;

    private static final class Target {

        final Chunk chunk;
        final boolean inner;
        boolean skipped;
        final int[][] blocks;
        byte[][] stored;
        byte[][] relit;
        InitialLightCoordinator.Generation generation;

        Target(final Chunk chunk, final boolean inner) {
            this.chunk = chunk;
            this.inner = inner;
            this.blocks = ChunkLightHelper.copyBlocks(chunk.getBlockStorageArray(), 0xFFFF);
        }
    }

    private static final class WrongCells {

        final int[] bySection = new int[WorldUtil.getTotalSections()];
        final List<String> examples = new ArrayList<>();
        int count;
        Chunk lastExample;
    }

    private LightVerifier(final World world, final WorldLightManager manager, final ICommandSender sender, final int centerX, final int centerZ,
        final int radius) {
        this.world = world;
        this.manager = manager;
        this.sender = sender;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radius = radius;
    }

    /** On the server, callable from any thread: RCon runs commands on its own. */
    public static void start(final World world, final WorldLightManager manager, final ICommandSender sender, final int centerX, final int centerZ,
        final int radius) {
        if (!world.isRemote && !ServerThreadUtil.isCallingFromMinecraftThread()) {
            WorldLightManager.scheduleOnServer(() -> start(world, manager, sender, centerX, centerZ, radius));
            return;
        }
        if (manager.lightCheckRunning) {
            sender.addChatMessage(new ChatComponentText("A light check is already running in this world."));
            return;
        }
        sender.addChatMessage(new ChatComponentText("Checking light in radius " + radius + " around chunk (" + centerX + ", " + centerZ + "); the area gets relit."));
        final LightVerifier verifier = new LightVerifier(world, manager, sender, centerX, centerZ, radius);
        manager.lightCheckRunning = true;
        verifier.advance(verifier::copyStored);
    }

    private void advance(final Runnable next) {
        this.stepStart = System.nanoTime();
        try {
            whenSettled(next);
            this.longestStepNs = Math.max(this.longestStepNs, System.nanoTime() - this.stepStart);
        } catch (final Throwable t) {
            this.manager.lightCheckRunning = false;
            Supernova.LOG.error("Light check aborted", t);
        }
    }

    private void copyStored() {
        for (int dz = -this.radius; dz <= this.radius; ++dz) {
            for (int dx = -this.radius; dx <= this.radius; ++dx) {
                final Chunk chunk = this.manager.getLoadedChunk(this.centerX + dx, this.centerZ + dz);
                final boolean inner = Math.max(Math.abs(dx), Math.abs(dz)) < this.radius;
                if (chunk == null) {
                    if (inner) ++this.skipped;
                    continue;
                }
                final Target target = new Target(chunk, inner);
                if (target.inner) target.stored = copyLight(chunk);
                this.targets.add(target);
            }
        }
        relight();
        whenSettled(this::copyFirstRelight);
    }

    private void copyFirstRelight() {
        skipUnfinished();
        for (final Target target : this.targets) {
            if (target.inner && !target.skipped) target.relit = copyLight(target.chunk);
        }
        relight();
        whenSettled(this::compareSecondRelight);
    }

    private void compareSecondRelight() {
        skipUnfinished();
        for (final Target target : this.targets) {
            if (isStillLoaded(target)) findChangedBlocks(target);
            if (this.changedBlocks.size() > MAX_CHANGED) {
                this.manager.lightCheckRunning = false;
                final String stopped = "Supernova verify STOPPED: more than " + MAX_CHANGED + " blocks changed during the check. Try again once the area is quiet.";
                Supernova.LOG.info(stopped);
                this.sender.addChatMessage(new ChatComponentText(stopped));
                return;
            }
        }
        for (final Target target : this.targets) {
            if (!target.inner) continue;
            if (target.skipped) {
                ++this.skipped;
                continue;
            }
            ++this.compared;
            compare(target, copyLight(target.chunk));
        }
        this.manager.lightCheckRunning = false;
        report();
    }

    private boolean isStillLoaded(final Target target) {
        return this.manager.getLoadedChunk(target.chunk.xPosition, target.chunk.zPosition) == target.chunk;
    }

    private void relight() {
        // All before the first relight is queued: it seeds from usable neighbors, and stale light there would survive both rounds.
        for (final Target target : this.targets) {
            if (!isStillLoaded(target)) continue;
            ((SupernovaChunk) target.chunk).setLightReady(false);
            ((SupernovaChunk) target.chunk).setLightUsable(false);
        }
        for (final Target target : this.targets) {
            target.generation = isStillLoaded(target) ? this.manager.relightAndResend(target.chunk.xPosition, target.chunk.zPosition, target.chunk) : null;
        }
    }

    private void skipUnfinished() {
        for (final Target target : this.targets) {
            if (target.generation == null || !target.generation.published || !isStillLoaded(target)) target.skipped = true;
        }
    }

    private SettableFuture<Void> nextPending() {
        for (final Target target : this.targets) {
            if (target.generation != null && !target.generation.done.isDone()) return target.generation.done;
        }
        for (int dz = -(this.radius + 1); dz <= this.radius + 1; ++dz) {
            for (int dx = -(this.radius + 1); dx <= this.radius + 1; ++dx) {
                final SettableFuture<Void> pending = this.manager.anyWorkFuture(this.centerX + dx, this.centerZ + dz);
                if (pending != null) return pending;
            }
        }
        return null;
    }

    private void whenSettled(final Runnable next) {
        if (!this.manager.isRunning()) return;
        final SettableFuture<Void> pending = nextPending();
        if (pending == null) {
            next.run();
            return;
        }
        pending.addListener(() -> defer(() -> advance(next)), Runnable::run);
    }

    /** The caller may hold the coordinator lock or be inside a light task, so the task must never run inline. */
    private void defer(final Runnable task) {
        if (this.world.isRemote) {
            this.manager.afterNextClientDrain(task);
        } else if (ServerThreadUtil.isCallingFromMinecraftThread()) {
            // addScheduledTask runs inline on the server thread.
            ForkJoinPool.commonPool().execute(() -> WorldLightManager.scheduleOnServer(task));
        } else {
            WorldLightManager.scheduleOnServer(task);
        }
    }

    /** Indexed by section, then lane, then channel; absent channels are resolved the way readers see them. */
    private static byte[][] copyLight(final Chunk chunk) {
        final SupernovaChunk ext = (SupernovaChunk) chunk;
        final byte[][] planes = new byte[WorldUtil.getTotalSections() * PLANES][];
        for (int section = 0; section < WorldUtil.getTotalSections(); ++section) {
            final int idx = section + WorldUtil.getMinSection() - WorldUtil.getMinLightSection();
            final int base = section * PLANES;

            final byte[] skyR = copyChannel(ext.getSkyNibblesR(), idx, FULL);
            planes[base] = skyR;
            planes[base + 1] = copyChannel(ext.getSkyNibblesG(), idx, skyR);
            planes[base + 2] = copyChannel(ext.getSkyNibblesB(), idx, skyR);

            final byte[] blockR = copyChannel(ext.getBlockNibblesR(), idx, ZERO);
            planes[base + 3] = blockR;
            planes[base + 4] = ext.getBlockNibblesG() == null ? blockR : copyChannel(ext.getBlockNibblesG(), idx, ZERO);
            planes[base + 5] = ext.getBlockNibblesB() == null ? blockR : copyChannel(ext.getBlockNibblesB(), idx, ZERO);
        }
        return planes;
    }

    private static byte[] copyChannel(final SWMRNibbleArray[] nibbles, final int idx, final byte[] absent) {
        if (nibbles == null || nibbles[idx] == null) return absent;
        final byte[] data = new byte[SWMRNibbleArray.ARRAY_SIZE];
        return switch (nibbles[idx].snapshotVisible(data, 0)) {
            case SWMRNibbleArray.VISIBLE_ABSENT -> absent;
            case SWMRNibbleArray.VISIBLE_ZERO -> ZERO;
            case SWMRNibbleArray.VISIBLE_FULL -> FULL;
            default -> Arrays.equals(data, ZERO) ? ZERO : Arrays.equals(data, FULL) ? FULL : data;
        };
    }

    private void findChangedBlocks(final Target target) {
        final int[][] now = ChunkLightHelper.copyBlocks(target.chunk.getBlockStorageArray(), 0xFFFF);
        for (int section = 0; section < now.length; ++section) {
            if (Arrays.equals(now[section], target.blocks[section])) continue;
            for (int cell = 0; cell < now[section].length; ++cell) {
                if (now[section][cell] == target.blocks[section][cell]) continue;
                this.changedBlocks.add(new int[] { (target.chunk.xPosition << 4) | (cell & 15), ((section + WorldUtil.getMinSection()) << 4) | (cell >>> 8),
                    (target.chunk.zPosition << 4) | ((cell >>> 4) & 15), target.blocks[section][cell] >> 4, now[section][cell] >> 4 });
                if (this.changedBlocks.size() > MAX_CHANGED) return;
            }
        }
    }

    /** Whether the cell is within reach of a changed block: 15 steps, and for sky light any distance below it. */
    private static boolean isNearChangedBlock(final List<int[]> changes, final int lane, final int x, final int y, final int z) {
        for (final int[] changed : changes) {
            final int dy = lane == SKY ? Math.max(0, y - changed[1]) : Math.abs(y - changed[1]);
            if (Math.abs(x - changed[0]) + Math.abs(z - changed[2]) + dy <= 15) return true;
        }
        return false;
    }

    private List<int[]> changesInReach(final Chunk chunk) {
        final List<int[]> changes = new ArrayList<>();
        for (final int[] changed : this.changedBlocks) {
            if (Math.abs((changed[0] >> 4) - chunk.xPosition) <= 1 && Math.abs((changed[2] >> 4) - chunk.zPosition) <= 1) changes.add(changed);
        }
        return changes;
    }

    private void compare(final Target target, final byte[][] again) {
        final List<int[]> changes = changesInReach(target.chunk);
        for (int section = 0; section < WorldUtil.getTotalSections(); ++section) {
            for (int lane = 0; lane < LANE_NAMES.length; ++lane) {
                final int plane = section * PLANES + lane * CHANNELS;
                if (samePlanes(target.stored, target.relit, plane) && samePlanes(target.relit, again, plane)) continue;
                for (int cell = 0; cell < 16 * 16 * 16; ++cell) {
                    final int stored = rgb(target.stored, plane, cell);
                    final int relit = rgb(target.relit, plane, cell);
                    if (relit != rgb(again, plane, cell)) {
                        ++this.unstable;
                    } else if (stored != relit) {
                        final int x = (target.chunk.xPosition << 4) | (cell & 15);
                        final int y = ((section + WorldUtil.getMinSection()) << 4) | (cell >>> 8);
                        final int z = (target.chunk.zPosition << 4) | ((cell >>> 4) & 15);
                        final boolean near = isNearChangedBlock(changes, lane, x, y, z);
                        if (near) ++this.unstable;
                        final WrongCells[] kind = near ? this.nearChange : channelSum(stored) >= channelSum(relit) ? this.bright : this.dark;
                        record(kind[lane], target.chunk, section, x, y, z, stored, relit);
                    }
                }
            }
        }
    }

    private static void record(final WrongCells kind, final Chunk chunk, final int section, final int x, final int y, final int z, final int stored, final int relit) {
        ++kind.count;
        ++kind.bySection[section];
        // One per chunk, or a single cave fills the list.
        if (kind.lastExample == chunk || kind.examples.size() >= EXAMPLES_PER_KIND) return;
        kind.lastExample = chunk;
        kind.examples.add(String.format("%d,%d,%d stored=0x%03X relit=0x%03X top=%d", x, y, z, stored, relit, chunk.getHeightValue(x & 15, z & 15)));
    }

    private static boolean samePlanes(final byte[][] a, final byte[][] b, final int plane) {
        for (int i = plane; i < plane + CHANNELS; ++i) {
            if (!Arrays.equals(a[i], b[i])) return false;
        }
        return true;
    }

    private static int rgb(final byte[][] planes, final int plane, final int cell) {
        final int shift = (cell & 1) << 2;
        final int i = cell >>> 1;
        return (((planes[plane][i] >>> shift) & 0xF) << 8) | (((planes[plane + 1][i] >>> shift) & 0xF) << 4)
            | ((planes[plane + 2][i] >>> shift) & 0xF);
    }

    private static int channelSum(final int rgb) {
        return (rgb >>> 8) + ((rgb >>> 4) & 0xF) + (rgb & 0xF);
    }

    private void report() {
        final int wrongSky = this.bright[SKY].count + this.dark[SKY].count;
        final int wrongBlock = this.bright[BLOCK].count + this.dark[BLOCK].count;
        final boolean pass = wrongSky == 0 && wrongBlock == 0 && this.compared > 0;
        final String side = this.world.isRemote ? "client" : "server";
        final String result = String.format("Supernova verify %s side=%s chunks=%d wrongSky=%d(bright %d, dark %d) wrongBlock=%d(bright %d, dark %d) unstable=%d skipped=%d longestStepMs=%d",
            pass ? "PASS" : "FAIL", side, this.compared, wrongSky, this.bright[SKY].count, this.dark[SKY].count, wrongBlock, this.bright[BLOCK].count,
            this.dark[BLOCK].count, this.unstable, this.skipped, Math.max(this.longestStepNs, System.nanoTime() - this.stepStart) / 1_000_000L);
        Supernova.LOG.info(result);
        for (int lane = 0; lane < LANE_NAMES.length; ++lane) {
            logDetail(side, LANE_NAMES[lane] + " too bright", this.bright[lane]);
            logDetail(side, LANE_NAMES[lane] + " too dark", this.dark[lane]);
            logDetail(side, LANE_NAMES[lane] + " next to a block that changed", this.nearChange[lane]);
        }
        for (final int[] changed : this.changedBlocks.subList(0, Math.min(MAX_CHANGED_LOGGED, this.changedBlocks.size()))) {
            Supernova.LOG.info("Supernova verify detail side={} block changed during the check, {} in all: {},{},{} {} -> {}", side, this.changedBlocks.size(), changed[0], changed[1], changed[2],
                Block.blockRegistry.getNameForObject(Block.getBlockById(changed[3])), Block.blockRegistry.getNameForObject(Block.getBlockById(changed[4])));
        }
        this.sender.addChatMessage(new ChatComponentText(result + (wrongSky + wrongBlock > 0 ? " -- positions are in the log" : "")));
    }

    private static void logDetail(final String side, final String name, final WrongCells kind) {
        if (kind.count == 0) return;
        final StringBuilder sections = new StringBuilder();
        for (int section = 0; section < kind.bySection.length; ++section) {
            if (kind.bySection[section] == 0) continue;
            sections.append(" y").append((section + WorldUtil.getMinSection()) << 4).append('=').append(kind.bySection[section]);
        }
        Supernova.LOG.info("Supernova verify detail side={} {}: {} cells, by section{}; e.g. {}", side, name, kind.count, sections, String.join("; ", kind.examples));
    }
}
