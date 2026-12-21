package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.api.LightColorRegistry;
import com.mitchej123.supernova.api.PackedColorLight;
import com.mitchej123.supernova.api.TranslucencyRegistry;
import com.mitchej123.supernova.light.LightRegistries;
import com.mitchej123.supernova.light.SWMRNibbleArray;
import com.mitchej123.supernova.light.engine.BlockEngineBFSTest.EngineKind;
import com.mitchej123.supernova.light.engine.MCBootstrap.TestIds;
import com.mitchej123.supernova.light.engine.ExpectedLightSolver.Cell;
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
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.util.Arrays;
import java.util.Random;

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
        BLUE_LAMP(register(TestIds.FIXTURE_BLUE_LAMP, Lamp.class, Material.glass, 0), 0, new Cell(0x24F, 0, 0, true));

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
    private static final class Lamp extends Block {

        private Lamp() {super(Material.glass);}

        @Override
        public boolean isOpaqueCube() {return false;}
    }

    private static final int SIZE_Z = 16, MIN_SECTION = 4, MIN_Y = MIN_SECTION << 4;

    private final EngineKind lane;
    private final SupernovaRGBEngine engine;
    private final Chunk[] chunks;
    /** Null until the chunk is lit. */
    private final SWMRNibbleArray[][][] light;
    private final boolean[][] emptiness;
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

    private LightFixture(EngineKind lane, int sizeY, long seed, boolean late, Kind[] palette) {
        this.lane = lane;
        this.engine = (SupernovaRGBEngine) lane.create();
        this.chunks = new Chunk[lane == EngineKind.BLOCK ? 2 : 1];
        this.light = new SWMRNibbleArray[this.chunks.length][][];
        this.emptiness = new boolean[this.chunks.length][];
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
            this.chunks[cx] = new Chunk(MCBootstrap.getServerWorld(), cx, 0);
        }
    }

    /** Two chunks for block light, to cover a seam; one for sky, whose neighbors would let in light the solver cannot see. */
    LightFixture(EngineKind lane, long seed, boolean late, Kind... palette) {
        this(lane, 32, seed, late, palette);
        for (int cx = 0; cx < this.chunks.length; cx++) {
            for (int sy = MIN_SECTION; sy < MIN_SECTION + this.sizeY / 16; sy++) {
                this.chunks[cx].getBlockStorageArray()[sy] = new TestSection(sy << 4, false);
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
        this(lane, sections * 16, 0, false, null);
        for (int z = 0; z < SIZE_Z; z++) {
            for (int x = 0; x < this.sizeX; x++) {
                place(x, 0, z, Kind.STONE);
            }
        }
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
        final boolean lit = this.light[cx] != null;
        if (section == null) {
            if (kind == Kind.AIR) return;
            storage[sectionY] = section = new TestSection(sectionY << 4, false);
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
            final Chunk chunk = this.chunks[cx];
            this.light[cx] = new SWMRNibbleArray[][] { SupernovaEngine.getFilledEmptyLight(), SupernovaEngine.getFilledEmptyLight(), SupernovaEngine.getFilledEmptyLight() };
            openCaches(cx);
            this.emptiness[cx] = this.engine.handleEmptySectionChanges(chunk, SupernovaEngine.getEmptySectionsForChunk(chunk), true);
            this.engine.lightChunk(chunk, false);
            publish();
        }
    }

    void applyEdits() {
        this.edits++;
        process(takeSections(), takePositions());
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
            openCaches(cx);
            if (sections[cx] != null) {
                final boolean[] ret = this.engine.handleEmptySectionChanges(this.chunks[cx], sections[cx], false);
                if (ret != null) this.emptiness[cx] = ret;
            }
            if (!positions[cx].isEmpty()) {
                this.engine.processBlockPositionChanges(this.chunks[cx], cx, 0, positions[cx]);
            }
            publish();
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

    /** Stands in for {@link SupernovaEngine#setupCaches}, which needs the mixin-applied world and chunks. */
    private void openCaches(int centerX) {
        this.engine.setupEncodeOffset(centerX * 16 + 7, 128, 7);
        for (int cx = 0; cx < this.chunks.length; cx++) {
            if (this.light[cx] == null) continue;
            this.engine.setChunkInCache(cx, 0, this.chunks[cx]);
            this.engine.setEmptinessMapCache(cx, 0, this.emptiness[cx]);
            this.engine.setBlocksForChunkInCache(cx, 0, this.chunks[cx].getBlockStorageArray());
            this.engine.setNibblesForChunkInCache(cx, 0, this.light[cx][0]);
            this.engine.setChannelNibblesForChunkInCache(this.engine.nibbleCacheR, cx, 0, this.light[cx][0]);
            this.engine.setChannelNibblesForChunkInCache(this.engine.nibbleCacheG, cx, 0, this.light[cx][1]);
            this.engine.setChannelNibblesForChunkInCache(this.engine.nibbleCacheB, cx, 0, this.light[cx][2]);
        }
    }

    private void publish() {
        this.engine.updateVisible();
        this.engine.destroyCaches();
    }

    private int published(int x, int y, int z) {
        final SWMRNibbleArray[][] channels = this.light[x >> 4];
        final int section = ((MIN_Y + y) >> 4) - WorldUtil.getMinLightSection(), local = BFSTestHelper.localIndex(x, y, z);
        return PackedColorLight.pack(channels[0][section].getVisible(local), channels[1][section].getVisible(local), channels[2][section].getVisible(local));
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
            fail(this.lane + " " + (this.palette == null ? "layout" : Arrays.toString(this.palette)) + " seed " + this.seed + (this.edits == 0 ? " initial" : " edit " + this.edits) + ": " + wrong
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
