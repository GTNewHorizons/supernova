# Supernova

RGB colored lighting engine for Minecraft 1.7.10. Replaces the vanilla lighting engines with a queue-based BFS propagator inspired by [Starlight](https://github.com/PaperMC/Starlight).

Both block light and sky light are propagated per-channel (R, G, B) using 4-bit-per-channel nibble arrays. A scalar (non-RGB) mode is also available for a fast Starlight-equivalent engine without color. 

Blocks can provide dynamic colored emission via the `ColoredLightSource` interface or be assigned static colors through config files. Per-channel light absorption is configurable via the `ColoredTranslucency` interface or `TranslucencyRegistry` API.

## Features

- Full RGB colored block light and sky light. Torches, glowstone, lava, and modded blocks all emit colored light.
- Scalar (non-RGB) mode for a fast Starlight-inspired engine without color.
- Colored glass and translucent blocks filter light by color.
- Multiple light blending modes (configurable in-game).
- Threaded lighting. Sky and block light update on separate worker threads for minimal TPS impact.
- Customizable block colors and translucency via config files.
- Works with Angelica rendering pipeline and vanilla.

## API

- `ColoredLightSource` / `PositionalColoredLightSource` - dynamic RGB emission per block (metadata or position-dependent)
- `ColoredTranslucency` / `PositionalColoredTranslucency` - per-channel light absorption
- `FaceLightOcclusion` - directional light opacity override per face
- `LightColorRegistry` / `TranslucencyRegistry` - register block colors and translucency at init
- `PackedColorLight` - utilities for the `0x0R0G0B` packed format
- `LightColors` - named color palette constants

## Dependencies

**Required:**
* [GTNHLib](https://github.com/GTNewHorizons/GTNHLib)
* [Hodgepodge](https://github.com/GTNewHorizons/Hodgepodge) (>= 2.7.179)

**Optional:**
* [ChunkAPI](https://github.com/LegacyModdingMC/ChunkAPI) (requires [FalsePatternLib](https://github.com/FalsePattern/FalsePatternLib)) - required for RGB mode persistence; without it, Supernova forces scalar mode
* [Angelica](https://github.com/GTNewHorizons/Angelica) (>= 2.1.61, RGB-aware rendering; falls back to vanilla tinting without it)
* [EndlessIDs](https://github.com/GTMEGA/EndlessIDs)

## Incompatibilities

Supernova replaces the vanilla lighting engine, and does so in such a fashion that it's incompatible with other lighting engines and mixins.

* ArchaicFix - Phosphor - Phosphor must be disabled.
* CoreTweaks - fixHeightmapRange/lightFixStare - Config/Mixin must be disabled.
* Lumi/RPLE - Incompatible. 

## Configuration

- `config/supernova.cfg` - lighting mode (`RGB` or `SCALAR`), client blend mode
- `config/supernova-colors.cfg` - per-block RGB emission overrides
- `config/supernova-translucency.cfg` - per-block RGB absorption overrides

## Commands

`/supernova` needs permission level 2. `/csupernova` is open to every player: it runs entirely on the client and never contacts the server.

- `/supernova verify <radius>` compares the stored light in the chunks within `<radius>` (max 4) of you with a fresh relight, then prints and logs `Supernova verify PASS` or `FAIL`. Chunks on the outer ring of the radius are relit but not compared. The check repairs the area as a side effect. It stops without a result if more than 1,000 blocks change meanwhile, and only one can run per world.
- `/csupernova verify <radius>` does the same against the client's own copy of the chunks. Run it first: the server's relight resends chunks to the client.
- `/supernova relight [<cx> <cz> | <radius>]` relights your chunk, the given chunk, or the loaded chunks within `<radius>` (max 8) of you; `/csupernova relight` does it on the client's copy.
- `/supernova colors <dump|reload>` (server command only, permission level 4) writes the light color registry to `config/supernova-colors.cfg`, or reloads that file; relight to update lit chunks.
- `/supernova translucency <dump|reload>` (server command only, permission level 4) does the same for `config/supernova-translucency.cfg`.

For developers, `scripts/light-flyby.sh verify <scene>` runs a flyby scene from `scripts/scenes/` and reports its verify result.

## Credits

- [Starlight](https://github.com/PaperMC/Starlight) by SpottedLeaf (LGPL-3.0). Architecture and core algorithms (BFS propagation, SWMR nibble arrays, deferred lighting) are derived from Starlight's design.
- [Pulsar](https://github.com/Sumire-Labs/Pulsar) by Sumire Labs (LGPL-3.0). A 1.12.2 lighting engine derived from Supernova; several fixes and optimizations are ported back from it.
