package com.mitchej123.supernova.light;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.world.chunk.Chunk;

/** Past 64 block changes a tick vanilla resends whole sections, with light the server copied before relighting: keep the client's own and relight the changes. */
public final class SectionUpdate {

    private final Chunk chunk;
    private final int sectionMask;
    private final int[][] oldBlocks;
    private int missingSections;
    private final SWMRNibbleArray[][] light;

    public final IntOpenHashSet changedPositions = new IntOpenHashSet();
    public Boolean[] changedSections;

    /** Call before the packet is applied. */
    public SectionUpdate(final Chunk chunk, final int sectionMask) {
        this.chunk = chunk;
        this.sectionMask = sectionMask;
        this.oldBlocks = ChunkLightHelper.copyBlocks(chunk.getBlockStorageArray(), sectionMask);
        for (int section = 0; section < this.oldBlocks.length; ++section) {
            if (chunk.getBlockStorageArray()[section] == null) this.missingSections |= 1 << section;
        }
        final SupernovaChunk ext = (SupernovaChunk) chunk;
        this.light = new SWMRNibbleArray[][] { ext.getSkyNibbles(), ext.getSkyNibblesG(), ext.getSkyNibblesB(), ext.getBlockNibblesR(), ext.getBlockNibblesG(),
            ext.getBlockNibblesB() };
        for (int i = 0; i < this.light.length; ++i) {
            if (this.light[i] != null) this.light[i] = this.light[i].clone();
        }
    }

    /** Call after the packet is applied. */
    public void finish() {
        final SupernovaChunk ext = (SupernovaChunk) this.chunk;
        ext.setSkyNibbles(this.light[0]);
        ext.setSkyNibblesG(this.light[1]);
        ext.setSkyNibblesB(this.light[2]);
        ext.setBlockNibblesR(this.light[3]);
        ext.setBlockNibblesG(this.light[4]);
        ext.setBlockNibblesB(this.light[5]);
        ext.syncLightToVanilla();

        final int[][] newBlocks = ChunkLightHelper.copyBlocks(this.chunk.getBlockStorageArray(), this.sectionMask);
        for (int section = 0; section < newBlocks.length; ++section) {
            final int[] before = this.oldBlocks[section], after = newBlocks[section];
            final boolean created = (this.missingSections & 1 << section) != 0 && this.chunk.getBlockStorageArray()[section] != null;
            if (before == after && !created) continue;
            if (before == ChunkLightHelper.NO_BLOCKS) {
                if (this.changedSections == null) this.changedSections = new Boolean[newBlocks.length];
                this.changedSections[section] = Boolean.FALSE;
            }
            for (int cell = 0; cell < after.length; ++cell) {
                if (before[cell] != after[cell]
                    && LightRegistries.changesLight(before[cell] >> 4, before[cell] & 15, after[cell] >> 4, after[cell] & 15)) {
                    this.changedPositions.add(ChunkLightHelper.packPosition(section, cell));
                }
            }
        }
    }
}
