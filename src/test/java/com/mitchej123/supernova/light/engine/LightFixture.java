package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.api.ExtendedWorld;
import com.mitchej123.supernova.api.LightColorRegistry;
import com.mitchej123.supernova.api.PackedColorLight;
import com.mitchej123.supernova.api.TranslucencyRegistry;
import com.mitchej123.supernova.light.ChunkLightHelper;
import com.mitchej123.supernova.light.LightRegistries;
import com.mitchej123.supernova.light.SWMRNibbleArray;
import com.mitchej123.supernova.light.SectionUpdate;
import com.mitchej123.supernova.light.TestChunk;
import com.mitchej123.supernova.light.engine.BlockEngineBFSTest.EngineKind;
import com.mitchej123.supernova.light.engine.MCBootstrap.TestIds;
import com.mitchej123.supernova.light.engine.ExpectedLightSolver.Cell;
import com.mitchej123.supernova.util.SnapshotChunkMap;
import com.mitchej123.supernova.util.WorldUtil;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLeaves;
import net.minecraft.block.BlockOldLeaf;
import net.minecraft.block.BlockStainedGlass;
import net.minecraft.block.BlockStairs;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockWoodSlab;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;

final class LightFixture {

    private static final int STAIRS_UPSIDE_DOWN_WEST = 4;

    /** Cells are written by hand: deriving them from the engine's registries would let the solver share the engine's bugs. */
    enum Kind {

        AIR(Blocks.air, 0, new Cell(0, 0, 0, true)),
        STONE(Blocks.stone, 0, new Cell(0, 0xFFF, 0, false)),
        WATER(register(TestIds.FIXTURE_WATER, BlockStaticLiquid.class, Material.water, 3), 0, new Cell(0, 0x333, 0, false)),
        RED_GLASS(register(TestIds.FIXTURE_STAINED_GLASS, BlockStainedGlass.class, Material.glass, 0), 14, new Cell(0, 0x0FF, 0, true)),
        TINTED_GLASS(register(TestIds.FIXTURE_TINTED_GLASS, BlockStainedGlass.class, Material.glass, 0), 0, new Cell(0, 0x055, 0, true)),
        FAST_LEAVES(register(TestIds.FIXTURE_FAST_LEAVES, BlockOldLeaf.class, Material.leaves, 1), 0, new Cell(0, 0x111, 0, false)),
        FANCY_LEAVES(register(TestIds.FIXTURE_FANCY_LEAVES, BlockOldLeaf.class, Material.leaves, 1), 0, new Cell(0, 0x111, 0, false)),
        BOTTOM_SLAB(register(TestIds.FIXTURE_SLAB, BlockWoodSlab.class, Material.wood, 255), 0, new Cell(0, 0, 0, false)),
        TOP_SLAB(BOTTOM_SLAB.block, 8, new Cell(0, 0, 1 << ExpectedLightSolver.UP, false)),
        STAIRS(register(TestIds.FIXTURE_STAIRS, BlockStairs.class, Material.wood, 255), STAIRS_UPSIDE_DOWN_WEST, new Cell(0, 0, 1 << ExpectedLightSolver.EAST | 1 << ExpectedLightSolver.UP, false)),
        WHITE_LAMP(register(TestIds.FIXTURE_WHITE_LAMP, Lamp.class, Material.glass, 0), 0, new Cell(0xFFF, 0, 0, true)),
        ORANGE_LAMP(register(TestIds.FIXTURE_ORANGE_LAMP, Lamp.class, Material.glass, 0), 0, new Cell(0xF93, 0, 0, true)),
        BLUE_LAMP(register(TestIds.FIXTURE_BLUE_LAMP, Lamp.class, Material.glass, 0), 0, new Cell(0x24F, 0, 0, true)),
        THROWER(register(TestIds.FIXTURE_THROWER, Thrower.class, Material.glass, 0), 0, new Cell(0, 0, 0, true));

        private final Block block;
        private final int meta;
        final Cell cell;

        Kind(Block block, int meta, Cell cell) {
            this.block = block;
            this.meta = meta;
            this.cell = cell;
        }

        private static Block register(int id, Class<? extends Block> type, Material material, int opacity) {
            return MCBootstrap.registerTestBlock(id, "fixture_" + id, type, material, opacity, false, 0);
        }

        /** Call before each class that uses the fixture: other tests clear the shared registries. */
        static void registerLightProperties() {
            for (final Kind lamp : new Kind[] { WHITE_LAMP, ORANGE_LAMP, BLUE_LAMP }) {
                LightColorRegistry.register(lamp.block, unpack(lamp.cell.emission()));
            }
            for (final Kind filter : new Kind[] { WATER, RED_GLASS, TINTED_GLASS, FAST_LEAVES, FANCY_LEAVES }) {
                final int f = filter.cell.filter();
                TranslucencyRegistry.registerTransmittance(filter.block, 15 - (f >> 8), 15 - (f >> 4 & 15), 15 - (f & 15));
            }
            ((BlockLeaves) FAST_LEAVES.block).setGraphicsLevel(false);
            ((BlockLeaves) FANCY_LEAVES.block).setGraphicsLevel(true);
            LightRegistries.rebuildAll();
        }
    }

    /** Without this override the lamps are opaque cubes, because {@code registerTestBlock}'s opaque flag doesn't change {@code isOpaqueCube()}. */
    private static class Lamp extends Block {

        private Lamp() {super(Material.glass);}

        @Override
        public boolean isOpaqueCube() {return false;}
    }

    /** The positional override keeps its emission out of the registry cache, so lighting has to call it. */
    private static final class Thrower extends Lamp {

        static boolean armed;

        @Override
        public int getLightValue() {
            if (armed) throw new IllegalStateException("thrower");
            return 0;
        }

        @Override
        public int getLightValue(IBlockAccess world, int x, int y, int z) {return getLightValue();}
    }

    static void armThrower(boolean armed) {
        Thrower.armed = armed;
    }

    private static final class FixtureSection extends TestSection {

        static boolean failSync;

        private FixtureSection(int y) {super(y, false);}

        @Override
        public void supernova$updateLightNonTrivial(boolean sky, boolean rangeNonTrivial, byte[] data, int trivialByte) {
            if (failSync) throw new IllegalStateException("sync");
            super.supernova$updateLightNonTrivial(sky, rangeNonTrivial, data, trivialByte);
        }
    }

    static void failSync(boolean fail) {
        FixtureSection.failSync = fail;
    }

    private static final class TestWorld extends WorldServer implements ExtendedWorld {

        private TestChunk[] chunks;

        private TestWorld() {super(null, null, null, 0, null, null);}

        @Override
        public Chunk supernova$getAnyChunkImmediately(int cx, int cz) {
            return cz == 0 && cx >= 0 && cx < this.chunks.length && this.chunks[cx].present ? this.chunks[cx] : null;
        }

        @Override
        public boolean supernova$hasChunkPendingLight(int cx, int cz) {return false;}
    }

    private static final int SIZE_Z = 16, MIN_SECTION = 4, MIN_Y = MIN_SECTION << 4;

    private final EngineKind lane;
    private final boolean scalar;
    private final SupernovaEngine engine;
    private final TestChunk[] chunks;
    private final int sizeX;
    private final int sizeY;
    private final Cell[] cells;
    private final long seed;
    private final Random random;
    private final Kind[] palette;
    private final boolean late;
    private final Boolean[][] pendingSections;
    private IntOpenHashSet[] pendingPositions;
    private Boolean[][] heldSections;
    private IntOpenHashSet[] heldPositions;
    private int edits;

    private LightFixture(EngineKind lane, boolean scalar, int chunkCount, int sizeY, long seed, boolean late, Kind[] palette) {
        this.lane = lane;
        this.scalar = scalar;
        final TestWorld world = MCBootstrap.allocate(TestWorld.class);
        if (scalar) {
            this.engine = new ScalarSkyEngine(world);
        } else {
            this.engine = lane == EngineKind.BLOCK ? new SupernovaBlockEngine(world, new SnapshotChunkMap()) : new SupernovaSkyEngine(world, new SnapshotChunkMap());
        }
        this.chunks = new TestChunk[chunkCount];
        world.chunks = this.chunks;
        this.pendingSections = new Boolean[this.chunks.length][];
        this.pendingPositions = newPositions();
        this.sizeX = this.chunks.length * 16;
        this.sizeY = sizeY;
        this.cells = new Cell[this.sizeX * sizeY * SIZE_Z];
        Arrays.fill(this.cells, Kind.AIR.cell);
        this.seed = seed;
        this.random = new Random(seed);
        this.palette = palette;
        this.late = late;
        for (int cx = 0; cx < this.chunks.length; cx++) {
            this.chunks[cx] = new TestChunk(world, cx);
        }
    }

    LightFixture(EngineKind lane, boolean scalar, long seed, boolean late, Kind... palette) {
        this(lane, scalar, defaultChunks(lane), 32, seed, late, palette);
        for (int cx = 0; cx < this.chunks.length; cx++) {
            for (int sy = MIN_SECTION; sy < MIN_SECTION + this.sizeY / 16; sy++) {
                this.chunks[cx].getBlockStorageArray()[sy] = new FixtureSection(sy << 4);
            }
        }
        // Closed below, and closed above for block light, because the engine lights the sections beyond and the solver does not.
        final Kind top = lane == EngineKind.BLOCK ? Kind.STONE : Kind.AIR;
        for (int y = 0; y < this.sizeY; y++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int x = 0; x < this.sizeX; x++) {
                    final boolean filled = this.random.nextInt(8) == 0;
                    place(x, y, z, y == 0 ? Kind.STONE : y == this.sizeY - 1 ? top : filled ? randomKind() : Kind.AIR);
                }
            }
        }
    }

    /** A section exists only once something is placed in it. */
    LightFixture(EngineKind lane, int sections) {
        this(lane, false, sections, defaultChunks(lane));
    }

    /** Chunks outside the layout are never loaded, so a second sky chunk lets in nothing the solver cannot see. */
    LightFixture(EngineKind lane, boolean scalar, int sections, int chunkCount) {
        this(lane, scalar, chunkCount, sections * 16, 0, false, null);
        for (int z = 0; z < SIZE_Z; z++) {
            for (int x = 0; x < this.sizeX; x++) {
                place(x, 0, z, Kind.STONE);
            }
        }
    }

    private static int defaultChunks(EngineKind lane) {
        return lane == EngineKind.BLOCK ? 2 : 1;
    }

    private IntOpenHashSet[] newPositions() {
        final IntOpenHashSet[] positions = new IntOpenHashSet[this.chunks.length];
        for (int cx = 0; cx < positions.length; cx++) {
            positions[cx] = new IntOpenHashSet();
        }
        return positions;
    }

    private Kind randomKind() {
        return this.palette[this.random.nextInt(this.palette.length)];
    }

    void place(int x, int y, int z, Kind kind) {
        final int cx = x >> 4, sectionY = (MIN_Y + y) >> 4;
        this.cells[index(x, y, z)] = kind.cell;
        final ExtendedBlockStorage[] storage = this.chunks[cx].getBlockStorageArray();
        ExtendedBlockStorage section = storage[sectionY];
        final boolean lit = this.chunks[cx].isLightUsable();
        if (section == null) {
            if (kind == Kind.AIR) return;
            storage[sectionY] = section = new FixtureSection(sectionY << 4);
            if (lit) {
                if (this.pendingSections[cx] == null) this.pendingSections[cx] = new Boolean[WorldUtil.getTotalSections()];
                this.pendingSections[cx][sectionY - WorldUtil.getMinSection()] = Boolean.FALSE;
            }
        }
        section.func_150818_a(x & 15, y & 15, z, kind.block);
        section.setExtBlockMetadata(x & 15, y & 15, z, kind.meta);
        if (lit) this.pendingPositions[cx].add(x & 15 | z << 4 | (MIN_Y + y) << 8);
    }

    void lightChunks() {
        for (int cx = 0; cx < this.chunks.length; cx++) {
            lightChunk(cx);
        }
    }

    void lightChunk(int cx) {
        this.engine.light(this.chunks[cx]);
        assertPublished();
        this.chunks[cx].setLightUsable(true);
    }

    /** Emptiness maps are not saved, so a chunk comes back without them. */
    void setPresent(int cx, boolean present) {
        this.chunks[cx].present = present;
        this.chunks[cx].skyEmptiness = null;
        this.chunks[cx].blockEmptiness = null;
    }

    void clearDirty() {
        for (final TestChunk chunk : this.chunks) {
            chunk.dirty = false;
        }
    }

    boolean anyDirty() {
        for (final TestChunk chunk : this.chunks) {
            if (chunk.dirty) return true;
        }
        return false;
    }

    void checkEdges(int cx) {
        final IntOpenHashSet sections = new IntOpenHashSet();
        for (int s = WorldUtil.getMinLightSection(); s <= WorldUtil.getMaxLightSection(); s++) {
            sections.add(s);
        }
        this.engine.checkChunkEdges(cx, 0, sections);
        assertPublished();
    }

    int edgeCheckWork(int cx) {
        this.engine.lastBfsIncreaseTotal = 0;
        this.engine.lastBfsDecreaseTotal = 0;
        checkEdges(cx);
        return this.engine.lastBfsIncreaseTotal + this.engine.lastBfsDecreaseTotal;
    }

    void applyEdits() {
        this.edits++;
        process(takeSections(), takePositions());
    }

    /** Applies the placements the way the client receives many at once: straight into the sections, along with outdated light. */
    void resendSections(int cx, Runnable placements) {
        final TestChunk chunk = this.chunks[cx];
        final SectionUpdate update = new SectionUpdate(chunk, 0xFFFF);
        placements.run();
        takeSections();
        takePositions();
        for (final SWMRNibbleArray[] nibbles : new SWMRNibbleArray[][] { chunk.skyR, chunk.skyG, chunk.skyB, chunk.blockR, chunk.blockG, chunk.blockB }) {
            if (nibbles != null) Arrays.fill(nibbles, new SWMRNibbleArray());
        }
        update.finish();
        this.engine.blocksChangedInChunk(cx, 0, update.changedPositions, update.changedSections);
        assertPublished();
    }

    private Boolean[][] takeSections() {
        final Boolean[][] sections = this.pendingSections.clone();
        Arrays.fill(this.pendingSections, null);
        return sections;
    }

    private IntOpenHashSet[] takePositions() {
        final IntOpenHashSet[] positions = this.pendingPositions;
        this.pendingPositions = newPositions();
        return positions;
    }

    private void process(Boolean[][] sections, IntOpenHashSet[] positions) {
        for (int cx = 0; cx < this.chunks.length; cx++) {
            if (sections[cx] == null && positions[cx].isEmpty()) continue;
            this.engine.blocksChangedInChunk(cx, 0, positions[cx], sections[cx]);
            assertPublished();
        }
    }

    /** Returns whether the engine has been told about every block change; late mode holds each batch back one edit. */
    boolean edit(int positions) {
        final int cx = this.random.nextInt(this.chunks.length);
        for (int n = 0; n < positions; n++) {
            final int x = this.random.nextInt(16), y = 1 + this.random.nextInt(this.sizeY - 2), z = this.random.nextInt(SIZE_Z);
            place(cx << 4 | x, y, z, this.random.nextBoolean() ? Kind.AIR : randomKind());
        }
        if (!this.late) {
            applyEdits();
            return true;
        }
        this.edits++;
        final Boolean[][] sections = takeSections();
        final IntOpenHashSet[] current = takePositions();
        if (this.heldPositions != null) process(this.heldSections, this.heldPositions);
        if (this.edits % 8 != 0) {
            this.heldSections = sections;
            this.heldPositions = current;
            return false;
        }
        process(sections, current);
        this.heldSections = null;
        this.heldPositions = null;
        return true;
    }

    void assertPublished() {
        assertCachesCleared();
        for (int cx = 0; cx < this.chunks.length; cx++) {
            final TestChunk chunk = this.chunks[cx];
            for (final SWMRNibbleArray[] nibbles : new SWMRNibbleArray[][] { chunk.skyR, chunk.skyG, chunk.skyB, chunk.blockR, chunk.blockG, chunk.blockB }) {
                if (nibbles == null) continue;
                for (int i = 0; i < nibbles.length; i++) {
                    if (nibbles[i].isDirty()) {
                        fail((this.scalar ? "scalar " : "") + this.lane + " seed " + this.seed + ": unpublished light in chunk " + cx + " section " + (WorldUtil.getMinLightSection() + i));
                    }
                }
            }
        }
    }

    void assertCachesCleared() {
        for (final SWMRNibbleArray nibble : this.engine.nibbleCache) assertNull(nibble);
        if (this.engine instanceof SupernovaRGBEngine rgb) {
            for (final int[] packed : rgb.packedRGBCache) assertNull(packed);
            for (final boolean dirty : rgb.packedCacheDirty) assertFalse(dirty);
        }
    }

    int vanillaBlockLight(int x, int y, int z) {
        return this.chunks[x >> 4].getBlockStorageArray()[(MIN_Y + y) >> 4].getExtBlocklightValue(x & 15, y & 15, z);
    }

    int published(int x, int y, int z) {
        final TestChunk chunk = this.chunks[x >> 4];
        final boolean sky = this.lane == EngineKind.SKY;
        final int section = ((MIN_Y + y) >> 4) - WorldUtil.getMinLightSection();
        final int r = ChunkLightHelper.readSkyChannel(sky ? chunk.skyR : chunk.blockR, section, x, y, z, sky ? 15 : 0);
        if (this.scalar) return PackedColorLight.pack(r, r, r);
        final int g = ChunkLightHelper.readSkyChannel(sky ? chunk.skyG : chunk.blockG, section, x, y, z, sky ? r : 0);
        final int b = ChunkLightHelper.readSkyChannel(sky ? chunk.skyB : chunk.blockB, section, x, y, z, sky ? r : 0);
        return PackedColorLight.pack(r, g, b);
    }

    void assertMatches() {
        final int[] expected = ExpectedLightSolver.solve(this.cells, this.sizeX, this.sizeY, SIZE_Z, this.lane == EngineKind.SKY);
        int wrong = 0;
        String first = null;
        for (int y = 0; y < this.sizeY; y++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int x = 0; x < this.sizeX; x++) {
                    final int want = unpack(expected[index(x, y, z)]);
                    final int got = published(x, y, z);
                    if (want != got && wrong++ == 0) {
                        first = String.format("(%d,%d,%d) expected %06X got %06X", x, MIN_Y + y, z, want, got);
                    }
                }
            }
        }
        if (wrong != 0) {
            fail((this.scalar ? "scalar " : "") + this.lane + " " + (this.palette == null ? "layout" : Arrays.toString(this.palette)) + " seed " + this.seed + (this.edits == 0 ? " initial" : " edit " + this.edits) + ": " + wrong
                + " wrong cells, first " + first);
        }
    }

    void assertUntinted() {
        int tinted = 0;
        String first = null;
        for (int y = 0; y < this.sizeY; y++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int x = 0; x < this.sizeX; x++) {
                    final int got = published(x, y, z);
                    final int r = PackedColorLight.red(got), g = PackedColorLight.green(got), b = PackedColorLight.blue(got);
                    if ((r != g || g != b) && tinted++ == 0) {
                        first = String.format("(%d,%d,%d) got %06X", x, MIN_Y + y, z, got);
                    }
                }
            }
        }
        if (tinted != 0) {
            fail(this.lane + " layout: " + tinted + " tinted cells, first " + first);
        }
    }

    private int index(int x, int y, int z) {
        return ExpectedLightSolver.index(x, y, z, this.sizeX, SIZE_Z);
    }

    private static int unpack(int rgb) {
        return PackedColorLight.pack(rgb >> 8, rgb >> 4 & 15, rgb & 15);
    }
}
