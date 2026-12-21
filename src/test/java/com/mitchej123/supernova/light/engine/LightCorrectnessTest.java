package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.light.engine.BlockEngineBFSTest.EngineKind;
import com.mitchej123.supernova.light.engine.LightFixture.Kind;
import com.mitchej123.supernova.light.engine.ExpectedLightSolver.Cell;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.mitchej123.supernova.light.engine.LightFixture.Kind.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class LightCorrectnessTest {

    private static final int SEEDS = 10;

    enum Row {

        BLOCK_LAMPS(EngineKind.BLOCK, 0, STONE, WHITE_LAMP, ORANGE_LAMP, BLUE_LAMP),
        BLOCK_LEAVES(EngineKind.BLOCK, 0, STONE, FAST_LEAVES, FANCY_LEAVES, WHITE_LAMP, ORANGE_LAMP),
        BLOCK_WATER(EngineKind.BLOCK, 0, STONE, WATER, WHITE_LAMP, ORANGE_LAMP),
        BLOCK_GLASS(EngineKind.BLOCK, 0, STONE, RED_GLASS, WHITE_LAMP, ORANGE_LAMP, BLUE_LAMP),
        BLOCK_SHAPES(EngineKind.BLOCK, 0, STONE, BOTTOM_SLAB, TOP_SLAB, STAIRS, WHITE_LAMP, ORANGE_LAMP),
        BLOCK_EDITS(EngineKind.BLOCK, 40, STONE, WATER, RED_GLASS, FAST_LEAVES, FANCY_LEAVES, WHITE_LAMP),
        SKY_STONE(EngineKind.SKY, 40, STONE),
        SKY_WATER(EngineKind.SKY, 40, STONE, WATER),
        SKY_GLASS(EngineKind.SKY, 40, STONE, RED_GLASS, TINTED_GLASS),
        SKY_LEAVES(EngineKind.SKY, 40, STONE, FAST_LEAVES, FANCY_LEAVES),
        SKY_SHAPES(EngineKind.SKY, 40, STONE, BOTTOM_SLAB, TOP_SLAB, STAIRS),
        SKY_LATE(EngineKind.SKY, 40, true, STONE, WATER, TINTED_GLASS);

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
            final LightFixture fixture = new LightFixture(row.lane, seed, row.late, row.palette);
            fixture.lightChunks();
            fixture.assertMatches();
            for (int edit = 0; edit < row.edits; edit++) {
                if (fixture.edit(1 + edit % 4)) {
                    fixture.assertMatches();
                }
            }
        }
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
