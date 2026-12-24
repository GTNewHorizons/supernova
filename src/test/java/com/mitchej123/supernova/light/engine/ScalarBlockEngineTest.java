package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.api.FaceLightOcclusion;
import com.mitchej123.supernova.light.SWMRNibbleArray;
import com.mitchej123.supernova.light.engine.MCBootstrap.TestIds;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

class ScalarBlockEngineTest {

    /** A vanilla bottom slab closes no face under Forge's isSideSolid, so the closed bottom is declared here. */
    private static final class ClosedBottomSlab extends Block implements FaceLightOcclusion {

        private ClosedBottomSlab() {super(Material.wood);}

        @Override
        public int getDirectionalLightOpacity(int meta, ForgeDirection face) {
            return face == ForgeDirection.DOWN ? 255 : 0;
        }
    }

    private static final int SECTION = 4, X = 8, Z = 8, BOTTOM = 66, TOP = 72;

    private static Block slab, brightLamp, midLamp, dimLamp;

    private ScalarBlockEngine engine;
    private ExtendedBlockStorage section;

    @BeforeAll
    static void registerBlocks() {
        slab = MCBootstrap.registerTestBlock(TestIds.SCALAR_SLAB, "scalar_slab", ClosedBottomSlab.class, 255, false, 0);
        brightLamp = MCBootstrap.registerTestBlock(TestIds.SCALAR_BRIGHT_LAMP, "scalar_bright_lamp", Block.class, 0, false, 15);
        dimLamp = MCBootstrap.registerTestBlock(TestIds.SCALAR_DIM_LAMP, "scalar_dim_lamp", Block.class, 0, false, 5);
        midLamp = MCBootstrap.registerTestBlock(TestIds.SCALAR_MID_LAMP, "scalar_mid_lamp", Block.class, 0, false, 12);
        FaceOcclusion.registerDefaults();
    }

    @BeforeEach
    void buildShaft() {
        this.engine = new ScalarBlockEngine(MCBootstrap.getServerWorld());
        this.engine.setupEncodeOffset(7, 64, 7);
        this.section = new TestSection(SECTION << 4, false);
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    this.section.func_150818_a(x, y, z, Blocks.stone);
                }
            }
        }
        for (int y = BOTTOM; y <= TOP; y++) {
            set(y, Blocks.air);
        }
        final int index = 5 * 5 * SECTION + this.engine.chunkSectionIndexOffset;
        this.engine.sectionCache[index] = this.section;
        this.engine.nibbleCache[index] = new SWMRNibbleArray();
    }

    private void set(int y, Block block) {
        this.section.func_150818_a(X, y & 15, Z, block);
    }

    private void change(int y, Block block) {
        set(y, block);
        this.engine.checkBlock(X, y, Z);
        this.engine.performLightDecrease();
    }

    private int[] shaftBottomUp() {
        final int[] levels = new int[TOP - BOTTOM + 1];
        for (int y = BOTTOM; y <= TOP; y++) {
            levels[y - BOTTOM] = this.engine.getLightLevel(X, y, Z);
        }
        return levels;
    }

    @Test
    void slabPlacedInLitCellDarkensWhatItCloses() {
        change(TOP, brightLamp);
        assertArrayEquals(new int[] { 9, 10, 11, 12, 13, 14, 15 }, shaftBottomUp());

        change(69, slab);
        assertArrayEquals(new int[] { 0, 0, 0, 12, 13, 14, 15 }, shaftBottomUp());
    }

    @Test
    void removingBrightSourceClearsLightBehindDimmerOne() {
        change(69, dimLamp);
        change(TOP, brightLamp);
        assertArrayEquals(new int[] { 9, 10, 11, 12, 13, 14, 15 }, shaftBottomUp());

        change(TOP, Blocks.air);
        assertArrayEquals(new int[] { 2, 3, 4, 5, 4, 3, 2 }, shaftBottomUp());
    }

    @Test
    void swappingLampForDimmerOneKeepsItsLightOnAdjacentSource() {
        change(69, dimLamp);
        change(70, brightLamp);
        change(70, midLamp);
        assertArrayEquals(new int[] { 8, 9, 10, 11, 12, 11, 10 }, shaftBottomUp());
    }

    @Test
    void changedLightIsPublished() {
        change(TOP, brightLamp);
        this.engine.updateVisible();
        final SWMRNibbleArray nibble = this.engine.nibbleCache[5 * 5 * SECTION + this.engine.chunkSectionIndexOffset];
        assertFalse(nibble.isDirty());
        assertEquals(9, nibble.getVisible(X, BOTTOM, Z));
    }

    @Test
    void readsBlocksWhileTheirHighIdArrayIsStillBeingPublished() {
        this.section.setBlockMSBArray(MCBootstrap.allocate(NibbleArray.class));
        assertSame(Blocks.stone, this.engine.getBlock(X, BOTTOM - 1, Z));
        assertEquals(Block.getIdFromBlock(Blocks.stone), this.engine.getBlockIdFast(5 * 5 * SECTION + this.engine.chunkSectionIndexOffset, X, (BOTTOM - 1) & 15, Z));
    }
}
