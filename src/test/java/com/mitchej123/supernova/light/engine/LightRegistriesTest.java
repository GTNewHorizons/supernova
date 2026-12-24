package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.api.ExtendedWorld;
import com.mitchej123.supernova.api.TranslucencyRegistry;
import com.mitchej123.supernova.light.ChunkLightHelper;
import com.mitchej123.supernova.light.LightRegistries;
import com.mitchej123.supernova.light.SWMRNibbleArray;
import com.mitchej123.supernova.light.TestChunk;
import com.mitchej123.supernova.light.engine.LightFixture.Kind;
import com.mitchej123.supernova.util.SnapshotChunkMap;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LightRegistriesTest {

    private record State(String name, Block block, int meta) {}

    private static final List<State> STATES = new ArrayList<>();
    private static State ore, clearBlock, whiteGlass, redGlass;

    @BeforeAll
    static void register() throws ReflectiveOperationException {
        Kind.registerLightProperties();
        final Field block = Kind.class.getDeclaredField("block"), meta = Kind.class.getDeclaredField("meta");
        block.setAccessible(true);
        meta.setAccessible(true);
        for (final Kind kind : Kind.values()) {
            STATES.add(new State(kind.name(), (Block) block.get(kind), meta.getInt(kind)));
        }
        ore = new State("ore", MCBootstrap.registerTestBlock(240, "registries_ore", Block.class, 255, true, 0), 0);
        clearBlock = new State("clear", MCBootstrap.registerTestBlock(241, "registries_clear", Block.class, Material.plants, 0, false, 0), 0);
        final Block glass = MCBootstrap.registerTestBlock(242, "registries_glass", Block.class, Material.glass, 0, false, 0);
        TranslucencyRegistry.registerTransmittance(glass, 0, 14, 14, 14);
        TranslucencyRegistry.registerTransmittance(glass, 14, 15, 0, 0);
        whiteGlass = new State("whiteGlass", glass, 0);
        redGlass = new State("redGlass", glass, 14);
        STATES.add(ore);
        STATES.add(clearBlock);
        STATES.add(whiteGlass);
        STATES.add(redGlass);
        LightRegistries.rebuildAll();
    }

    private static State of(Kind kind) {
        return STATES.get(kind.ordinal());
    }

    private static boolean changes(State from, State to) {
        return LightRegistries.changesLight(Block.getIdFromBlock(from.block), from.meta, Block.getIdFromBlock(to.block), to.meta);
    }

    @Test
    void changesThatCanAlterLightAreKept() {
        assertFalse(changes(of(Kind.STONE), ore));
        assertTrue(changes(of(Kind.ORANGE_LAMP), of(Kind.BLUE_LAMP)));
        assertTrue(changes(of(Kind.BOTTOM_SLAB), of(Kind.TOP_SLAB)));
        assertTrue(changes(whiteGlass, redGlass));
        assertTrue(changes(of(Kind.TINTED_GLASS), of(Kind.AIR)));
        assertTrue(changes(of(Kind.THROWER), of(Kind.AIR)));
        assertTrue(changes(of(Kind.THROWER), of(Kind.THROWER)), "its light may depend on more than id and metadata");
        assertTrue(LightRegistries.metaAffectsLight(Block.getIdFromBlock(of(Kind.THROWER).block)));
    }

    @Test
    void skippedChangesLeaveEveryPublishedCellAlone() {
        int skipped = 0;
        for (final State from : STATES) {
            for (final State to : STATES) {
                if (from == to || changes(from, to)) continue;
                skipped++;
                for (int engine = 0; engine < 4; engine++) {
                    assertArrayEquals(light(engine, from), light(engine, to), from.name + " -> " + to.name + " engine " + engine);
                }
            }
        }
        assertTrue(skipped > 0);
    }

    private static final class TestWorld extends WorldServer implements ExtendedWorld {

        private TestChunk chunk;

        private TestWorld() {super(null, null, null, 0, null, null);}

        @Override
        public Chunk supernova$getAnyChunkImmediately(int cx, int cz) {
            return cx == 0 && cz == 0 ? this.chunk : null;
        }

        @Override
        public boolean supernova$hasChunkPendingLight(int cx, int cz) {return false;}
    }

    private static int[] light(int engineIndex, State state) {
        final TestWorld world = MCBootstrap.allocate(TestWorld.class);
        final TestChunk chunk = new TestChunk(world, 0);
        world.chunk = chunk;
        final TestSection section = new TestSection(64, false);
        chunk.getBlockStorageArray()[4] = section;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                section.func_150818_a(x, 0, z, Blocks.stone);
                if (x < 8) section.func_150818_a(x, 8, z, Blocks.stone);
            }
        }
        section.func_150818_a(6, 2, 8, of(Kind.WHITE_LAMP).block);
        for (final int[] at : new int[][] { { 7, 2, 8 }, { 3, 1, 3 }, { 12, 5, 8 } }) {
            section.func_150818_a(at[0], at[1], at[2], state.block);
            section.setExtBlockMetadata(at[0], at[1], at[2], state.meta);
        }
        final SupernovaEngine engine = switch (engineIndex) {
            case 0 -> new SupernovaSkyEngine(world, new SnapshotChunkMap());
            case 1 -> new SupernovaBlockEngine(world, new SnapshotChunkMap());
            case 2 -> new ScalarSkyEngine(world);
            default -> new ScalarBlockEngine(world);
        };
        engine.light(chunk);
        final SWMRNibbleArray[][] channels = { chunk.skyR, chunk.skyG, chunk.skyB, chunk.blockR, chunk.blockG, chunk.blockB };
        final int[] cells = new int[channels.length * 48 * 256];
        int i = 0;
        for (final SWMRNibbleArray[] channel : channels) {
            for (int y = 48; y < 96; y++) {
                for (int cell = 0; cell < 256; cell++) {
                    cells[i++] = channel == null ? -1 : ChunkLightHelper.readSkyChannel(channel, (y >> 4) + 1, cell & 15, y, cell >> 4, -1);
                }
            }
        }
        return cells;
    }
}
