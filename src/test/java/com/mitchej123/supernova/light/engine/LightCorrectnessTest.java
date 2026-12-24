package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.light.SectionUpdate;
import com.mitchej123.supernova.light.TestChunk;
import com.mitchej123.supernova.light.engine.BlockEngineBFSTest.EngineKind;
import com.mitchej123.supernova.light.engine.LightFixture.Kind;
import com.mitchej123.supernova.light.engine.ExpectedLightSolver.Cell;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.mitchej123.supernova.light.engine.LightFixture.Kind.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LightCorrectnessTest {

    private static final int SEEDS = 10;

    enum Row {

        BLOCK_LAMPS(EngineKind.BLOCK, 40, STONE, WHITE_LAMP, ORANGE_LAMP, BLUE_LAMP),
        BLOCK_LEAVES(EngineKind.BLOCK, 0, STONE, FAST_LEAVES, FANCY_LEAVES, WHITE_LAMP, ORANGE_LAMP),
        BLOCK_WATER(EngineKind.BLOCK, 0, STONE, WATER, WHITE_LAMP, ORANGE_LAMP),
        BLOCK_GLASS(EngineKind.BLOCK, 0, STONE, RED_GLASS, WHITE_LAMP, ORANGE_LAMP, BLUE_LAMP),
        BLOCK_SHAPES(EngineKind.BLOCK, 40, STONE, BOTTOM_SLAB, TOP_SLAB, STAIRS, WHITE_LAMP, ORANGE_LAMP),
        BLOCK_EDITS(EngineKind.BLOCK, 40, STONE, WATER, RED_GLASS, FAST_LEAVES, FANCY_LEAVES, WHITE_LAMP),
        SKY_STONE(EngineKind.SKY, 40, STONE),
        SKY_WATER(EngineKind.SKY, 40, STONE, WATER),
        SKY_GLASS(EngineKind.SKY, 40, STONE, RED_GLASS, TINTED_GLASS),
        SKY_LEAVES(EngineKind.SKY, 40, STONE, FAST_LEAVES, FANCY_LEAVES),
        SKY_SHAPES(EngineKind.SKY, 40, STONE, BOTTOM_SLAB, TOP_SLAB, STAIRS),
        SKY_LATE(EngineKind.SKY, 40, true, STONE, WATER, TINTED_GLASS),
        SCALAR_SKY_STONE(EngineKind.SKY, 40, STONE),
        SCALAR_SKY_FILTERS(EngineKind.SKY, 40, STONE, WATER, FAST_LEAVES),
        SCALAR_SKY_SHAPES(EngineKind.SKY, 40, STONE, BOTTOM_SLAB, TOP_SLAB, STAIRS);

        private final EngineKind lane;
        private final int edits;
        private final boolean late;
        private final Kind[] palette;

        Row(EngineKind lane, int edits, Kind... palette) {
            this(lane, edits, false, palette);
        }

        Row(EngineKind lane, int edits, boolean late, Kind... palette) {
            this.lane = lane;
            this.edits = edits;
            this.late = late;
            this.palette = palette;
        }
    }

    @BeforeAll
    static void registerLightProperties() {
        Kind.registerLightProperties();
    }

    @ParameterizedTest
    @EnumSource(Row.class)
    void engineMatchesExpectedLight(Row row) {
        for (int seed = 0; seed < SEEDS; seed++) {
            final LightFixture fixture = new LightFixture(row.lane, row.name().startsWith("SCALAR"), seed, row.late, row.palette);
            fixture.lightChunks();
            fixture.assertMatches();
            for (int edit = 0; edit < row.edits; edit++) {
                if (fixture.edit(1 + edit % 4)) {
                    fixture.assertMatches();
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(EngineKind.class)
    void resentSectionsAreRelit(EngineKind lane) {
        final LightFixture fixture = new LightFixture(lane, 5);
        fixture.place(5, 1, 5, ORANGE_LAMP);
        fixture.lightChunks();
        fixture.assertMatches();
        fixture.resendSections(0, () -> {
            for (int z = 2; z < 14; z++) {
                for (int x = 2; x < 14; x++) {
                    fixture.place(x, 47, z, x == 7 && z == 7 ? WHITE_LAMP : STONE);
                }
            }
            fixture.place(5, 1, 5, AIR);
        });
        fixture.assertMatches();
    }

    @Test
    void settledBorderNeedsNoRelighting() {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, false, 0, false, STONE, WHITE_LAMP, ORANGE_LAMP, BLUE_LAMP);
        fixture.lightChunks();
        fixture.checkEdges(0);
        fixture.checkEdges(1);
        assertEquals(0, fixture.edgeCheckWork(0) + fixture.edgeCheckWork(1));
    }

    @Test
    void skyMatchesAfterBlocksPlacedInOpenSky() {
        final LightFixture fixture = new LightFixture(EngineKind.SKY, 2);
        fixture.lightChunks();
        fixture.assertMatches();
        for (int gap = 1; gap <= 3; gap++) {
            fixture.place(4 * gap, gap + 1, 8, STONE);
            fixture.applyEdits();
            fixture.assertMatches();
        }
    }

    @Test
    void skybaseBelowAPlacedBlockStaysUntinted() {
        final LightFixture fixture = new LightFixture(EngineKind.SKY, 5);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 8; x++) {
                fixture.place(x, 64, z, STONE);
            }
        }
        fixture.lightChunks();
        fixture.assertUntinted();
        fixture.place(12, 40, 8, STONE);
        fixture.applyEdits();
        fixture.assertUntinted();
    }

    @Test
    void sealedPitUnderSideLitRoomFillsAndGoesDark() {
        final LightFixture fixture = new LightFixture(EngineKind.SKY, 2);
        for (int y = 1; y <= 11; y++) {
            for (int z = 3; z <= 11; z++) {
                for (int x = 3; x <= 11; x++) {
                    fixture.place(x, y, z, STONE);
                }
            }
        }
        for (int y = 8; y <= 10; y++) {
            for (int z = 4; z <= 10; z++) {
                for (int x = 4; x <= 10; x++) {
                    fixture.place(x, y, z, AIR);
                }
            }
        }
        for (int y = 1; y <= 6; y++) {
            for (int z = 6; z <= 8; z++) {
                for (int x = 6; x <= 8; x++) {
                    fixture.place(x, y, z, AIR);
                }
            }
        }
        fixture.place(3, 8, 7, AIR);
        fixture.place(3, 9, 7, AIR);
        fixture.lightChunks();
        fixture.assertMatches();
        fixture.place(7, 7, 7, AIR);
        fixture.applyEdits();
        fixture.assertMatches();
        fixture.place(3, 8, 7, STONE);
        fixture.place(3, 9, 7, STONE);
        fixture.applyEdits();
        fixture.assertMatches();
    }

    private static void fill(LightFixture fixture, int fromX, int toX, int fromY, int toY, Kind kind) {
        for (int y = fromY; y <= toY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = fromX; x <= toX; x++) {
                    fixture.place(x, y, z, kind);
                }
            }
        }
    }

    private static void editWhileAbsent(LightFixture fixture, int absent, Runnable edit) {
        fixture.setPresent(absent, false);
        edit.run();
        fixture.applyEdits();
        fixture.setPresent(absent, true);
        fixture.checkEdges(absent);
        fixture.assertMatches();
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void sourceRemovedWhileTheNeighbourIsAbsent(int absent) {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, 2);
        final int removed = absent == 1 ? 14 : 17, kept = absent == 1 ? 13 : 18;
        fixture.place(removed, 8, 8, WHITE_LAMP);
        fixture.place(kept, 8, 8, WHITE_LAMP);
        fixture.lightChunks();
        fixture.assertMatches();
        editWhileAbsent(fixture, absent, () -> fixture.place(removed, 8, 8, AIR));
    }

    @Test
    void sourceAddedWhileTheNeighbourIsAbsent() {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, 2);
        fixture.lightChunks();
        editWhileAbsent(fixture, 1, () -> fixture.place(14, 8, 8, WHITE_LAMP));
    }

    @Test
    void staleLightOneLevelAboveItsAirNeighbourIsRemoved() {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, 2);
        fixture.place(14, 8, 8, WHITE_LAMP);
        fixture.place(12, 8, 8, WHITE_LAMP);
        fixture.lightChunks();
        editWhileAbsent(fixture, 1, () -> fixture.place(14, 8, 8, AIR));
    }

    @Test
    void staleLightAboveASlabAtTheBorderIsRemoved() {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, 2);
        fill(fixture, 16, 31, 10, 10, TOP_SLAB);
        fixture.place(13, 8, 8, WHITE_LAMP);
        fixture.lightChunks();
        fixture.assertMatches();
        editWhileAbsent(fixture, 1, () -> fill(fixture, 0, 15, 10, 10, TOP_SLAB));
    }

    @ParameterizedTest
    @EnumSource(EngineKind.class)
    void staleLightBehindAClosedSideAtTheBorderIsRemoved(EngineKind lane) {
        final LightFixture fixture = new LightFixture(lane, false, 2, 2);
        if (lane == EngineKind.BLOCK) {
            fixture.place(13, 8, 8, WHITE_LAMP);
        } else {
            fill(fixture, 0, 31, 10, 10, STONE);
            fixture.place(13, 10, 8, AIR);
        }
        fixture.lightChunks();
        fixture.assertMatches();
        editWhileAbsent(fixture, 1, () -> fill(fixture, 15, 15, 1, lane == EngineKind.BLOCK ? 31 : 9, STAIRS));
    }

    @Test
    void staleTintedSkyAtTheBorderIsRemoved() {
        final LightFixture fixture = new LightFixture(EngineKind.SKY, false, 2, 2);
        fill(fixture, 0, 31, 10, 10, STONE);
        fixture.place(14, 10, 8, TINTED_GLASS);
        fixture.place(13, 10, 8, TINTED_GLASS);
        fixture.lightChunks();
        fixture.assertMatches();
        editWhileAbsent(fixture, 1, () -> fixture.place(14, 10, 8, STONE));
    }

    @ParameterizedTest
    @EnumSource(EngineKind.class)
    void edgeCheckOfCorrectLightLeavesChunksUnchanged(EngineKind lane) {
        final LightFixture fixture = new LightFixture(lane, false, 5, 2);
        fixture.place(24, 40, 8, STONE);
        fixture.lightChunks();
        for (int cx = 0; cx < 2; cx++) {
            fixture.checkEdges(cx);
        }
        fixture.clearDirty();
        for (int cx = 0; cx < 2; cx++) {
            fixture.setPresent(cx, false);
            fixture.setPresent(cx, true);
            fixture.checkEdges(cx);
        }
        assertFalse(fixture.anyDirty(), "an unchanged chunk must not be saved again");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void blockPlacedFarAboveTerrainCastsShade(boolean scalar) {
        final LightFixture fixture = new LightFixture(EngineKind.SKY, scalar, 5, 1);
        fixture.lightChunks();
        for (int y = 32; y <= 48; y += 16) {
            fixture.place(4, y, 4, STONE);
            fixture.applyEdits();
            fixture.assertMatches();
        }
    }

    @Test
    void tintedSkyInASectionWithoutBlocksKeepsItsColor() {
        final LightFixture fixture = new LightFixture(EngineKind.SKY, false, 5, 3);
        fill(fixture, 0, 47, 72, 72, TINTED_GLASS);
        fixture.place(40, 40, 8, STONE);
        for (int cx = 2; cx >= 0; cx--) {
            fixture.lightChunk(cx);
        }
        fixture.assertMatches();
    }

    @Test
    void taskThatThrowsLeavesNothingForTheNext() {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, 2);
        fixture.lightChunk(0);
        fixture.place(24, 2, 8, WHITE_LAMP);
        fixture.place(24, 5, 8, THROWER);
        assertThrower(() -> fixture.lightChunk(1));
        assertEquals(0, fixture.vanillaBlockLight(24, 2, 8), "the chunk never received this light");
        fixture.place(4, 4, 4, STONE);
        fixture.applyEdits();
        fixture.lightChunk(1);
        fixture.assertMatches();
    }

    @Test
    void sectionCreatedWithoutBlocksIsReported() {
        final TestChunk chunk = new TestChunk(MCBootstrap.getServerWorld(), 0);
        final SectionUpdate update = new SectionUpdate(chunk, 0xFFFF);
        chunk.getBlockStorageArray()[5] = new TestSection(80, false);
        update.finish();
        assertEquals(Boolean.FALSE, update.changedSections[5]);
        assertNull(update.changedSections[4]);
        assertTrue(update.changedPositions.isEmpty());
    }

    private static IllegalStateException assertThrower(Executable task) {
        LightFixture.armThrower(true);
        try {
            final IllegalStateException failure = assertThrows(IllegalStateException.class, task);
            assertEquals("thrower", failure.getMessage());
            return failure;
        } finally {
            LightFixture.armThrower(false);
        }
    }

    private static LightFixture removedLampBesideThrower() {
        final LightFixture fixture = new LightFixture(EngineKind.BLOCK, 5);
        fixture.place(8, 4, 8, WHITE_LAMP);
        fixture.place(10, 4, 8, THROWER);
        fixture.lightChunks();
        fixture.place(8, 4, 8, AIR);
        fixture.place(8, 56, 8, STONE);
        return fixture;
    }

    @Test
    void taskThatThrowsPublishesWhatItWrote() {
        final LightFixture fixture = removedLampBesideThrower();
        assertThrower(fixture::applyEdits);
        fixture.assertPublished();
        assertEquals(0, fixture.published(8, 4, 8));
    }

    @Test
    void failureWhilePublishingKeepsTheFirstExceptionAndClearsTheCaches() {
        final LightFixture fixture = removedLampBesideThrower();
        LightFixture.failSync(true);
        try {
            final IllegalStateException failure = assertThrower(fixture::applyEdits);
            assertEquals(1, failure.getSuppressed().length);
        } finally {
            LightFixture.failSync(false);
        }
        fixture.assertCachesCleared();
    }

    private static int[] solve(int width, boolean sky, Cell... bottomUp) {
        return ExpectedLightSolver.solve(bottomUp, width, bottomUp.length / width, 1, sky);
    }

    @Test
    void solverMatchesHandWorkedCases() {
        final Cell air = AIR.cell, stone = STONE.cell, white = WHITE_LAMP.cell, orange = ORANGE_LAMP.cell, topSlab = TOP_SLAB.cell, bottomSlab = BOTTOM_SLAB.cell;
        final Cell water = WATER.cell, redGlass = RED_GLASS.cell;
        final Cell lid = new Cell(0, 0, 1 << ExpectedLightSolver.UP, true), tray = new Cell(0, 0, 1 << ExpectedLightSolver.DOWN, true);
        assertArrayEquals(new int[] { 0xF93, 0xE82, 0xD71 }, solve(3, false, orange, air, air), "falloff");
        assertArrayEquals(new int[] { 0xF93, 0xE82, 0xD71 }, ExpectedLightSolver.solve(new Cell[] { orange, air, air }, 1, 1, 3, false), "falloff along z");
        assertArrayEquals(new int[] { 0xFFF, 0xCCC, 0xBBB }, solve(3, false, white, water, air), "water");
        assertArrayEquals(new int[] { 0xFFF, 0xE00, 0xD00 }, solve(3, false, white, redGlass, air), "red glass");
        assertArrayEquals(new int[] { 0xFFF, 0x000, 0xBBB, 0xEEE, 0xDDD, 0xCCC }, solve(3, false, white, stone, air, air, air, air), "detour");
        assertArrayEquals(new int[] { 0x000, 0x000, 0xFFF }, solve(1, false, air, topSlab, white), "closed entry face");
        assertArrayEquals(new int[] { 0xFFF, 0xEEE, 0x000 }, solve(1, false, white, topSlab, air), "closed exit face");
        assertArrayEquals(new int[] { 0xFFF, 0xEEE, 0xDDD }, solve(1, false, white, bottomSlab, air), "open slab");
        assertArrayEquals(new int[] { 0xFFF, 0xEEE, 0xFFF, 0x000 }, solve(2, true, air, air, air, stone), "sky under an overhang");
        assertArrayEquals(new int[] { 0xBBB, 0xCCC, 0xFFF }, solve(1, true, air, water, air), "sky through water");
        assertArrayEquals(new int[] { 0xF00, 0xF00, 0xFFF }, solve(1, true, air, redGlass, air), "sky through red glass");
        assertArrayEquals(new int[] { 0x000, 0x000, 0xFFF }, solve(1, true, air, lid, air), "sky onto a closed top");
        assertArrayEquals(new int[] { 0x000, 0xFFF, 0xFFF }, solve(1, true, air, tray, air), "sky onto a closed bottom");
    }
}
