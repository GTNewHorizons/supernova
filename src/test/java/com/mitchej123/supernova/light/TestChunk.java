package com.mitchej123.supernova.light;

import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

public final class TestChunk extends Chunk implements SupernovaChunk {

    public boolean present = true;
    public boolean dirty;
    public SWMRNibbleArray[] skyR, skyG, skyB, blockR, blockG, blockB;
    public boolean[] skyEmptiness, blockEmptiness;
    private boolean usable;

    public TestChunk(World world, int cx) {super(world, cx, 0);}

    @Override
    public boolean isLightReady() {return this.usable;}

    @Override
    public boolean isLightUsable() {return this.usable;}

    @Override
    public void setLightReady(boolean ready) {}

    @Override
    public void setLightUsable(boolean usable) {this.usable = usable;}

    @Override
    public void syncLightToVanilla() {}

    @Override
    public void markLightDirty(boolean sky) {this.dirty = true;}

    @Override
    public void clearLightDirty(boolean sky) {}

    @Override
    public SWMRNibbleArray[] getSkyNibbles() {return this.skyR;}

    @Override
    public void setSkyNibbles(SWMRNibbleArray[] nibbles) {this.skyR = nibbles;}

    @Override
    public SWMRNibbleArray[] getSkyNibblesR() {return this.skyR;}

    @Override
    public SWMRNibbleArray[] getSkyNibblesG() {return this.skyG;}

    @Override
    public SWMRNibbleArray[] getSkyNibblesB() {return this.skyB;}

    @Override
    public void setSkyNibblesG(SWMRNibbleArray[] nibbles) {this.skyG = nibbles;}

    @Override
    public void setSkyNibblesB(SWMRNibbleArray[] nibbles) {this.skyB = nibbles;}

    @Override
    public boolean[] getSkyEmptinessMap() {return this.skyEmptiness;}

    @Override
    public void setSkyEmptinessMap(boolean[] map) {this.skyEmptiness = map;}

    @Override
    public SWMRNibbleArray[] getBlockNibblesR() {return this.blockR;}

    @Override
    public SWMRNibbleArray[] getBlockNibblesG() {return this.blockG;}

    @Override
    public SWMRNibbleArray[] getBlockNibblesB() {return this.blockB;}

    @Override
    public void setBlockNibblesR(SWMRNibbleArray[] nibbles) {this.blockR = nibbles;}

    @Override
    public void setBlockNibblesG(SWMRNibbleArray[] nibbles) {this.blockG = nibbles;}

    @Override
    public void setBlockNibblesB(SWMRNibbleArray[] nibbles) {this.blockB = nibbles;}

    @Override
    public boolean[] getBlockEmptinessMap() {return this.blockEmptiness;}

    @Override
    public void setBlockEmptinessMap(boolean[] map) {this.blockEmptiness = map;}
}
