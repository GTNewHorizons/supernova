package com.mitchej123.supernova.light.engine;

import it.unimi.dsi.fastutil.ints.IntArrayList;

/** Must not call engine, registry or packed-color code, or it will share their bugs. */
final class ExpectedLightSolver {

    /** Colors are 0xRGB, not PackedColorLight's 0x0R0G0B. */
    record Cell(int emission, int filter, int closedFaces, boolean passesSky) {

        private boolean closed(int face) {
            return (closedFaces >> face & 1) != 0;
        }
    }

    static final int EAST = 0, UP = 4, DOWN = 5;
    private static final int[][] STEPS = { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 0, 1 }, { 0, 0, -1 }, { 0, 1, 0 }, { 0, -1, 0 } };

    private final Cell[] cells;
    private final int sizeX, sizeY, sizeZ;

    private ExpectedLightSolver(Cell[] cells, int sizeX, int sizeY, int sizeZ) {
        this.cells = cells;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
    }

    /** Nothing enters from outside the grid except sky above the top layer, so callers must wall it in. */
    static int[] solve(Cell[] cells, int sizeX, int sizeY, int sizeZ, boolean sky) {
        final ExpectedLightSolver solver = new ExpectedLightSolver(cells, sizeX, sizeY, sizeZ);
        final int[] light = new int[cells.length];
        for (int shift = 0; shift <= 8; shift += 4) {
            final int[] channel = solver.flood(sky ? solver.directSkySeeds(shift) : solver.emitters(shift), shift);
            for (int i = 0; i < light.length; i++) light[i] |= channel[i] << shift;
        }
        return light;
    }

    static int index(int x, int y, int z, int sizeX, int sizeZ) {
        return x + sizeX * (z + sizeZ * y);
    }

    private int[] emitters(int shift) {
        final int[] seeds = new int[cells.length];
        for (int i = 0; i < seeds.length; i++) seeds[i] = cells[i].emission >> shift & 15;
        return seeds;
    }

    private int[] directSkySeeds(int shift) {
        final int[] seeds = new int[cells.length];
        final int layer = sizeX * sizeZ;
        for (int column = 0; column < layer; column++) {
            int level = 15;
            for (int y = sizeY - 1; y >= 0 && level > 0; y--) {
                final int i = column + layer * y;
                if (!cells[i].passesSky || cells[i].closed(UP) || (y < sizeY - 1 && cells[i + layer].closed(DOWN))) break;
                seeds[i] = level = Math.max(0, level - (cells[i].filter >> shift & 15));
            }
        }
        return seeds;
    }

    /** Drain brightest first, or a cell can spread before it reaches its final level. */
    private int[] flood(int[] level, int shift) {
        final IntArrayList[] byLevel = new IntArrayList[16];
        for (int l = 0; l < 16; l++) byLevel[l] = new IntArrayList();
        for (int i = 0; i < level.length; i++) byLevel[level[i]].add(i);

        for (int l = 15; l > 1; l--) {
            for (int n = 0; n < byLevel[l].size(); n++) {
                final int from = byLevel[l].getInt(n);
                if (level[from] != l) continue;
                final int x = from % sizeX, z = from / sizeX % sizeZ, y = from / sizeX / sizeZ;
                for (int face = 0; face < 6; face++) {
                    final int nx = x + STEPS[face][0], ny = y + STEPS[face][1], nz = z + STEPS[face][2];
                    if (nx < 0 || nx >= sizeX || ny < 0 || ny >= sizeY || nz < 0 || nz >= sizeZ) continue;
                    final int to = index(nx, ny, nz, sizeX, sizeZ);
                    if (cells[from].closed(face) || cells[to].closed(face ^ 1)) continue;
                    final int next = l - Math.max(1, cells[to].filter >> shift & 15);
                    if (next > level[to]) {
                        level[to] = next;
                        byLevel[next].add(to);
                    }
                }
            }
        }
        return level;
    }
}
