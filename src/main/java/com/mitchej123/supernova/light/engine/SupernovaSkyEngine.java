package com.mitchej123.supernova.light.engine;

import com.mitchej123.supernova.api.ColoredTranslucency;
import com.mitchej123.supernova.api.ExtendedSection;
import com.mitchej123.supernova.api.PackedColorLight;
import com.mitchej123.supernova.api.PositionalColoredTranslucency;
import com.mitchej123.supernova.api.TranslucencyRegistry;
import com.mitchej123.supernova.light.ChunkLightHelper;
import com.mitchej123.supernova.light.LightStats;
import com.mitchej123.supernova.light.SWMRNibbleArray;
import com.mitchej123.supernova.light.SupernovaChunk;
import com.mitchej123.supernova.util.SnapshotChunkMap;
import com.mitchej123.supernova.util.WorldUtil;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.util.Arrays;

public class SupernovaSkyEngine extends SupernovaRGBEngine {

    private static final int PROFILE_SPAN = 5 * 16;
    private static final int AIR_ID = Block.getIdFromBlock(Blocks.air);

    private final boolean[] nullPropagationCheckCache;
    private final IBlockAccess safeBlockAccess;

    private final int[] profileOffset = new int[PROFILE_SPAN * PROFILE_SPAN];
    private final int[] profileLength = new int[PROFILE_SPAN * PROFILE_SPAN];
    private final int[] profileStamp = new int[PROFILE_SPAN * PROFILE_SPAN];
    private final boolean[] profileSided = new boolean[PROFILE_SPAN * PROFILE_SPAN];
    private int[] profilePool = new int[256];
    private int profilePoolSize;
    private int profileTask = 1;

    private final int[] columnTop = new int[256];
    private final int[] columnBottom = new int[256];
    private final IntOpenHashSet singlePosition = new IntOpenHashSet();

    public SupernovaSkyEngine(final World world, final SnapshotChunkMap chunkMap) {
        super(true, world);
        this.safeBlockAccess = new SafeBlockAccess(chunkMap);
        this.nullPropagationCheckCache = new boolean[WorldUtil.getTotalLightSections()];
        this.increaseQueue = new long[1 << 18]; // 256K entries -- sky BFS covers far more blocks than block light
        this.decreaseQueue = new long[1 << 18]; // 256K entries -- avoids resize churn during initial lighting
    }

    @Override
    protected boolean isMaxLight(final int level) {return level == WHITE;}

    @Override
    protected void initNibble(final int chunkX, final int chunkY, final int chunkZ, final boolean extrude, final boolean initRemovedNibbles) {
        if (chunkY < this.minLightSection || chunkY > this.maxLightSection || this.getChunkInCache(chunkX, chunkZ) == null) {
            return;
        }
        final int idx = chunkX + 5 * chunkZ + (5 * 5) * chunkY + this.chunkSectionIndexOffset;
        // The packed cache can hold this task's unflushed writes, so an initialised section must keep it.
        if (isInitialised(this.nibbleCacheR[idx]) && isInitialised(this.nibbleCacheG[idx]) && isInitialised(this.nibbleCacheB[idx])) {
            return;
        }
        SWMRNibbleArray nibR = this.getNibbleFromCache(chunkX, chunkY, chunkZ);
        if (nibR == null) {
            if (!initRemovedNibbles) {
                return;
            }
            this.setNibbleInCache(chunkX, chunkY, chunkZ, nibR = new SWMRNibbleArray(null, true));
        }
        this.unpackDirtySection(idx);
        this.initNibble(this.nibbleCache, nibR, chunkX, chunkY, chunkZ, extrude);

        this.nibbleCacheR[idx] = this.nibbleCache[idx];

        this.initSkyChannel(this.nibbleCacheG, idx, chunkX, chunkY, chunkZ, extrude, initRemovedNibbles);
        this.initSkyChannel(this.nibbleCacheB, idx, chunkX, chunkY, chunkZ, extrude, initRemovedNibbles);

        releasePackedArray(this.packedRGBCache[idx]);
        this.packedRGBCache[idx] = null;
        this.packedCacheDirty[idx] = false;
    }

    private static boolean isInitialised(final SWMRNibbleArray nibble) {
        return nibble != null && !nibble.isNullNibbleUpdating();
    }

    private void initSkyChannel(final SWMRNibbleArray[] cache, final int idx, final int chunkX, final int chunkY, final int chunkZ, final boolean extrude,
            final boolean initRemovedNibbles) {
        SWMRNibbleArray nib = cache[idx];
        if (nib == null) {
            if (!initRemovedNibbles) return;
            cache[idx] = nib = new SWMRNibbleArray(null, true);
        }
        this.initNibble(cache, nib, chunkX, chunkY, chunkZ, extrude);
    }

    @Override
    protected void setNibbleNull(final int chunkX, final int chunkY, final int chunkZ) {
        final int idx = chunkX + 5 * chunkZ + (5 * 5) * chunkY + this.chunkSectionIndexOffset;
        final SWMRNibbleArray nibR = this.nibbleCache[idx];
        if (nibR != null) nibR.setNull();
        final SWMRNibbleArray nibG = this.nibbleCacheG[idx];
        if (nibG != null) nibG.setNull();
        final SWMRNibbleArray nibB = this.nibbleCacheB[idx];
        if (nibB != null) nibB.setNull();
        releasePackedArray(this.packedRGBCache[idx]);
        this.packedRGBCache[idx] = null;
        this.packedCacheDirty[idx] = false;
    }

    private void initNibble(final SWMRNibbleArray[] cache, final SWMRNibbleArray currNibble, final int chunkX, final int chunkY, final int chunkZ, final boolean extrude) {
        if (!currNibble.isNullNibbleUpdating()) {
            return;
        }

        final boolean[] emptinessMap = this.getEmptinessMap(chunkX, chunkZ);

        int lowestY = this.minLightSection - 1;
        for (int currY = this.maxSection; currY >= this.minSection; --currY) {
            if (emptinessMap == null) {
                final ExtendedBlockStorage current = this.getChunkSection(chunkX, currY, chunkZ);
                if (current == null || ((ExtendedSection) current).supernova$hasNoBlocks()) continue;
            } else if (emptinessMap[currY - this.minSection]) continue;
            lowestY = currY;
            break;
        }

        if (chunkY > lowestY) {
            currNibble.setNonNull();
            currNibble.setFull();
            return;
        }

        if (extrude) {
            for (int currY = chunkY + 1; currY <= this.maxLightSection; ++currY) {
                final int aboveIdx = chunkX + 5 * chunkZ + (5 * 5) * currY + this.chunkSectionIndexOffset;
                final SWMRNibbleArray nibble = cache[aboveIdx];
                if (nibble != null && !nibble.isNullNibbleUpdating()) {
                    this.unpackDirtySection(aboveIdx);
                    currNibble.setNonNull();
                    currNibble.extrudeLower(nibble);
                    break;
                }
            }
        } else {
            currNibble.setNonNull();
        }
    }

    @Override
    protected void saveChannelNibbles(final SupernovaChunk chunk, final SWMRNibbleArray[] g, final SWMRNibbleArray[] b) {
        chunk.setSkyNibblesG(g);
        chunk.setSkyNibblesB(b);
    }

    @Override
    protected void loadChannelNibbles(final SupernovaChunk chunk, final int cx, final int cz) {
        setChannelNibblesForChunkInCache(this.nibbleCacheR, cx, cz, chunk.getSkyNibblesR());
        setChannelNibblesForChunkInCache(this.nibbleCacheG, cx, cz, chunk.getSkyNibblesG());
        setChannelNibblesForChunkInCache(this.nibbleCacheB, cx, cz, chunk.getSkyNibblesB());
    }

    @Override
    protected void syncToVanilla(final ExtendedBlockStorage section, final SWMRNibbleArray nibR, final SWMRNibbleArray nibG, final SWMRNibbleArray nibB, final int minByte, final int maxByte) {
        final NibbleArray vanilla = section.getSkylightArray();
        if (vanilla == null) return;
        synchronized (section) {
            final boolean nonTrivial;
            if (nibR == null || nibR.isNullNibbleVisible()) {
                java.util.Arrays.fill(vanilla.data, minByte, maxByte + 1, (byte) 0xFF);
                nonTrivial = false;
            } else {
                nonTrivial = ChunkLightHelper.maxIntoVanilla(vanilla, nibR.getVisibleData(), ChunkLightHelper.visibleData(nibG), ChunkLightHelper.visibleData(nibB), minByte, maxByte, 0xFF);
            }
            ((ExtendedSection) section).supernova$updateLightNonTrivial(true, nonTrivial, vanilla.data, 0xFF);
        }
    }

    @Override
    protected boolean[] getEmptinessMap(final Chunk chunk) {
        return ((SupernovaChunk) chunk).getSkyEmptinessMap();
    }

    @Override
    protected void setEmptinessMap(final Chunk chunk, final boolean[] to) {
        ((SupernovaChunk) chunk).setSkyEmptinessMap(to);
    }

    @Override
    protected SWMRNibbleArray[] getNibblesOnChunk(final Chunk chunk) {
        return ((SupernovaChunk) chunk).getSkyNibbles();
    }

    @Override
    protected void setNibbles(final Chunk chunk, final SWMRNibbleArray[] to) {
        ((SupernovaChunk) chunk).setSkyNibbles(to);
    }

    @Override
    protected boolean canUseChunk(final Chunk chunk) {
        return ((SupernovaChunk) chunk).isLightUsable();
    }

    private void rewriteNibbleCacheForSkylight() {
        for (int index = 0, max = this.nibbleCache.length; index < max; ++index) {
            final SWMRNibbleArray nibble = this.nibbleCache[index];
            if (nibble != null && nibble.isNullNibbleUpdating()) {
                this.nibbleCache[index] = null;
                this.nibbleCacheR[index] = null;
                nibble.updateVisible();
                releasePackedArray(this.packedRGBCache[index]);
                this.packedRGBCache[index] = null;
                this.packedCacheDirty[index] = false;
            }
            final SWMRNibbleArray nibG = this.nibbleCacheG[index];
            if (nibG != null && nibG.isNullNibbleUpdating()) {
                this.nibbleCacheG[index] = null;
                nibG.updateVisible();
            }
            final SWMRNibbleArray nibB = this.nibbleCacheB[index];
            if (nibB != null && nibB.isNullNibbleUpdating()) {
                this.nibbleCacheB[index] = null;
                nibB.updateVisible();
            }
        }
    }

    private boolean checkNullSection(final int chunkX, final int chunkY, final int chunkZ, final boolean extrudeInitialised) {
        if (chunkY < this.minLightSection || chunkY > this.maxLightSection || this.nullPropagationCheckCache[chunkY - this.minLightSection]) {
            return false;
        }
        this.nullPropagationCheckCache[chunkY - this.minLightSection] = true;

        boolean needInitNeighbours = false;
        neighbour_search:
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                final SWMRNibbleArray nibble = this.getNibbleFromCache(dx + chunkX, chunkY, dz + chunkZ);
                if (nibble != null && !nibble.isNullNibbleUpdating()) {
                    needInitNeighbours = true;
                    break neighbour_search;
                }
            }
        }

        if (needInitNeighbours) {
            for (int dz = -1; dz <= 1; ++dz) {
                for (int dx = -1; dx <= 1; ++dx) {
                    this.initNibble(dx + chunkX, chunkY, dz + chunkZ, (dx | dz) == 0 ? extrudeInitialised : true, true);
                }
            }
        }

        return needInitNeighbours;
    }

    private static int fullMask(final int value) {
        return ~PackedColorLight.channelPresenceMask(value ^ PackedColorLight.ALL_CHANNELS) & PackedColorLight.ALL_CHANNELS;
    }

    private void invalidateProfiles() {
        if (++this.profileTask == 0) {
            Arrays.fill(this.profileStamp, 0);
            this.profileTask = 1;
        }
        this.profilePoolSize = 0;
    }

    private int profileSlot(final int worldX, final int worldZ) {
        final int lx = worldX + (this.chunkOffsetX << 4);
        final int lz = worldZ + (this.chunkOffsetZ << 4);
        if ((lx | lz) < 0 || lx >= PROFILE_SPAN || lz >= PROFILE_SPAN) {
            return -1;
        }
        final int slot = lx + PROFILE_SPAN * lz;
        if (this.profileStamp[slot] != this.profileTask) {
            this.profileOffset[slot] = this.profilePoolSize;
            this.buildProfile(slot, worldX, worldZ);
            this.profileLength[slot] = this.profilePoolSize - this.profileOffset[slot];
            this.profileStamp[slot] = this.profileTask;
        }
        return slot;
    }

    private void appendProfilePair(final int y, final int value) {
        if (this.profilePoolSize + 2 > this.profilePool.length) {
            this.profilePool = Arrays.copyOf(this.profilePool, this.profilePool.length * 2);
        }
        this.profilePool[this.profilePoolSize++] = y;
        this.profilePool[this.profilePoolSize++] = value;
    }

    private void buildProfile(final int slot, final int worldX, final int worldZ) {
        final int chunkX = worldX >> 4;
        final int chunkZ = worldZ >> 4;
        if (this.getChunkInCache(chunkX, chunkZ) == null) {
            this.appendProfilePair(Integer.MAX_VALUE, 0);
            this.profileSided[slot] = false;
            return;
        }

        final boolean airPasses = !TranslucencyRegistry.hasExplicitEntry(AIR_ID);
        boolean sided = false;
        int value = WHITE;
        Block above = Blocks.air;
        long[] aboveBits = FaceOcclusion.sidedFaceBits(AIR_ID);
        int aboveMeta = 0;
        int aboveOpacity = 0;

        for (int y = (this.maxLightSection << 4) | 15; y >= (this.minLightSection << 4); --y) {
            final int sectionIndex = chunkX + 5 * chunkZ + (5 * 5) * (y >> 4) + this.chunkSectionIndexOffset;
            final ExtendedBlockStorage section = this.sectionCache[sectionIndex];
            if (section == null || ((ExtendedSection) section).supernova$hasNoBlocks()) {
                above = Blocks.air;
                aboveBits = FaceOcclusion.sidedFaceBits(AIR_ID);
                aboveMeta = 0;
                aboveOpacity = 0;
                y &= ~15;
                continue;
            }
            final Block current = this.getBlockFast(sectionIndex, worldX & 15, y & 15, worldZ & 15);
            if (current == Blocks.air && above == Blocks.air && airPasses) {
                continue;
            }
            final int currentId = this.lastBlockId;
            final int meta = section.getExtBlockMetadata(worldX & 15, y & 15, worldZ & 15);
            final long[] bits = FaceOcclusion.sidedFaceBits(currentId);
            final int opacity = current.getLightOpacity();

            final int next;
            if (stopsDirectSky(above, aboveBits, aboveMeta, aboveOpacity, current, bits, meta, opacity)) {
                next = 0;
            } else if (current instanceof ColoredTranslucency || current instanceof PositionalColoredTranslucency || TranslucencyRegistry.hasExplicitEntry(currentId)
                    || opacity > 1) {
                next = PackedColorLight.packedSubRGB(value, TranslucencyRegistry.getPackedAbsorption(this.safeBlockAccess, current, meta, worldX, y, worldZ));
            } else {
                next = value;
            }

            if (next != value) {
                this.appendProfilePair(y, next);
                value = next;
                if (value == 0) {
                    break;
                }
            }
            sided |= bits != FaceOcclusion.NOT_SIDED;
            above = current;
            aboveBits = bits;
            aboveMeta = meta;
            aboveOpacity = opacity;
        }
        this.profileSided[slot] = sided;
    }

    private static boolean stopsDirectSky(final Block above, final long[] aboveBits, final int aboveMeta, final int aboveOpacity, final Block current, final long[] bits,
            final int meta, final int opacity) {
        if (aboveOpacity > 0 && FaceOcclusion.isFaceSolid(aboveBits, above, aboveMeta, AxisDirection.NEGATIVE_Y.ordinal())) {
            return true;
        }
        return opacity > 0 && FaceOcclusion.isFaceSolid(bits, current, meta, AxisDirection.POSITIVE_Y.ordinal());
    }

    /** Direct sky channels below 15: stored full channels are already recognized as sources, so untinted columns add nothing. */
    private int tintedDirectAt(final int worldX, final int worldY, final int worldZ) {
        final int slot = this.profileSlot(worldX, worldZ);
        if (slot < 0) {
            return 0;
        }
        final int[] profile = this.profilePool;
        int value = WHITE;
        for (int i = this.profileOffset[slot], end = i + this.profileLength[slot]; i < end && profile[i] >= worldY; i += 2) {
            value = profile[i + 1];
        }
        return value == WHITE ? 0 : value & ~fullMask(value);
    }

    @Override
    protected void checkChunkEdges(final Chunk chunk, final int fromSection, final int toSection) {
        Arrays.fill(this.nullPropagationCheckCache, false);
        this.invalidateProfiles();
        this.rewriteNibbleCacheForSkylight();
        final int chunkX = chunk.xPosition;
        final int chunkZ = chunk.zPosition;
        for (int y = toSection; y >= fromSection; --y) {
            this.checkNullSection(chunkX, y, chunkZ, true);
        }
        super.checkChunkEdges(chunk, fromSection, toSection);
    }

    @Override
    protected void prepareBatchedEdgeChecks(final int chunkX, final int chunkZ) {
        Arrays.fill(this.nullPropagationCheckCache, false);
        this.invalidateProfiles();
        this.rewriteNibbleCacheForSkylight();
        for (int y = this.maxLightSection; y >= this.minLightSection; --y) {
            this.checkNullSection(chunkX, y, chunkZ, true);
        }
    }

    @Override
    protected void checkChunkEdge(final int chunkX, final int chunkY, final int chunkZ) {
        final int currIdx = chunkX + 5 * chunkZ + (5 * 5) * chunkY + this.chunkSectionIndexOffset;
        final SWMRNibbleArray currNibble = this.nibbleCache[currIdx];
        if (currNibble == null) return;

        final LightStats s = this.stats;

        for (final AxisDirection direction : ONLY_HORIZONTAL_DIRECTIONS) {
            final int neighbourOffX = direction.x;
            final int neighbourOffZ = direction.z;
            final int nIdx = (chunkX + neighbourOffX) + 5 * (chunkZ + neighbourOffZ) + (5 * 5) * chunkY + this.chunkSectionIndexOffset;
            final SWMRNibbleArray neighbourNibble = this.nibbleCache[nIdx];
            if (neighbourNibble == null) continue;
            if (this.areBothEdgeSectionsFull(currIdx, nIdx)) {
                if (s != null) s.edgeSectionPairsSkippedFull.incrementAndGet();
                continue;
            }
            if (this.areBothEdgeSectionsZero(currIdx, nIdx)) {
                if (s != null) s.edgeSectionPairsSkippedZero.incrementAndGet();
                continue;
            }

            if (s != null) s.edgeSectionPairsChecked.incrementAndGet();

            if (this.packedRGBCache[currIdx] == null) this.packSectionToCache(currIdx);
            if (this.packedRGBCache[nIdx] == null) this.packSectionToCache(nIdx);
            final int[] cPacked = this.packedRGBCache[currIdx];
            final int[] nPacked = this.packedRGBCache[nIdx];
            if (cPacked == null || nPacked == null) continue;

            final int incX, incZ, startX, startZ;
            if (neighbourOffX != 0) {
                incX = 0;
                incZ = 1;
                startX = direction.x < 0 ? chunkX << 4 : chunkX << 4 | 15;
                startZ = chunkZ << 4;
            } else {
                incX = 1;
                incZ = 0;
                startZ = neighbourOffZ < 0 ? chunkZ << 4 : chunkZ << 4 | 15;
                startX = chunkX << 4;
            }

            int centerDelayedChecks = 0;
            int neighbourDelayedChecks = 0;
            int blocksTrivial = 0;
            int blocksConsistency = 0;
            int blocksRecalc = 0;
            int blocksMismatch = 0;
            for (int currY = chunkY << 4, maxY = currY | 15; currY <= maxY; ++currY) {
                for (int i = 0, currX = startX, currZ = startZ; i < 16; ++i, currX += incX, currZ += incZ) {
                    final int neighbourX = currX + neighbourOffX;
                    final int neighbourZ = currZ + neighbourOffZ;

                    final int currentIndex = (currX & 15) | ((currZ & 15) << 4) | ((currY & 15) << 8);
                    final int currentLevel = cPacked[currentIndex];

                    final int neighbourIndex = (neighbourX & 15) | ((neighbourZ & 15) << 4) | ((currY & 15) << 8);
                    final int neighbourLevel = nPacked[neighbourIndex];

                    if (currentLevel == 0 && neighbourLevel == 0) {
                        blocksTrivial++;
                        continue;
                    }
                    if (currentLevel == WHITE && neighbourLevel == WHITE) {
                        blocksTrivial++;
                        continue;
                    }

                    // Neither attenuated side can exceed the other on any channel, so the edge is provably consistent.
                    final int attN = PackedColorLight.packedSubRGB(neighbourLevel, MIN_ABSORPTION);
                    final int attC = PackedColorLight.packedSubRGB(currentLevel, MIN_ABSORPTION);
                    if (!PackedColorLight.anyComponentGreater(attN, currentLevel) && !PackedColorLight.anyComponentGreater(attC, neighbourLevel)) {
                        blocksConsistency++;
                        continue;
                    }

                    blocksRecalc += 2;
                    if (this.calculateLightValue(currX, currY, currZ, currentLevel) != currentLevel) {
                        this.chunkCheckDelayedUpdatesCenter[centerDelayedChecks++] = currentIndex;
                        blocksMismatch++;
                    }
                    if (this.calculateLightValue(neighbourX, currY, neighbourZ, neighbourLevel) != neighbourLevel) {
                        this.chunkCheckDelayedUpdatesNeighbour[neighbourDelayedChecks++] = neighbourIndex;
                        blocksMismatch++;
                    }
                }
            }

            if (s != null) {
                s.edgeBlocksTotal.addAndGet(256);
                s.edgeBlocksSkippedTrivial.addAndGet(blocksTrivial);
                s.edgeBlocksSkippedConsistency.addAndGet(blocksConsistency);
                s.edgeBlocksRecalculated.addAndGet(blocksRecalc);
                s.edgeBlocksMismatched.addAndGet(blocksMismatch);
            }

            final int currentChunkOffX = chunkX << 4;
            final int currentChunkOffZ = chunkZ << 4;
            final int neighbourChunkOffX = (chunkX + direction.x) << 4;
            final int neighbourChunkOffZ = (chunkZ + direction.z) << 4;
            final int chunkOffY = chunkY << 4;
            for (int i = 0, len = Math.max(centerDelayedChecks, neighbourDelayedChecks); i < len; ++i) {
                if (i < centerDelayedChecks) {
                    final int value = this.chunkCheckDelayedUpdatesCenter[i];
                    this.checkBlock(currentChunkOffX | (value & 15), chunkOffY | (value >>> 8), currentChunkOffZ | ((value >>> 4) & 0xF));
                }
                if (i < neighbourDelayedChecks) {
                    final int value = this.chunkCheckDelayedUpdatesNeighbour[i];
                    this.checkBlock(neighbourChunkOffX | (value & 15), chunkOffY | (value >>> 8), neighbourChunkOffZ | ((value >>> 4) & 0xF));
                }
            }
        }
    }

    @Override
    protected void checkBlock(final int worldX, final int worldY, final int worldZ) {
        final int encodeOffset = this.coordinateOffset;
        final int currentLevel = this.getLightLevel(worldX, worldY, worldZ);
        final int sources = currentLevel & fullMask(currentLevel) | this.tintedDirectAt(worldX, worldY, worldZ);

        this.setLightLevel(worldX, worldY, worldZ, sources);
        if (sources != 0) {
            final int sectionIndex = (worldX >> 4) + 5 * (worldZ >> 4) + (5 * 5) * (worldY >> 4) + this.chunkSectionIndexOffset;
            this.appendToIncreaseQueue(encodeCoords(worldX, worldZ, worldY, encodeOffset)
                    | PackedColorLightQueue.encodeQueuePackedRGB(sources)
                    | (((long) ALL_DIRECTIONS_BITSET) << RGB_DIR_SHIFT)
                    | sidedFlag(this.getBlockIdFast(sectionIndex, worldX & 15, worldY & 15, worldZ & 15)));
        }
        // Even an unchanged full source must decrease: its block may have closed faces it used to light through.
        this.appendToDecreaseQueue(encodeCoords(worldX, worldZ, worldY, encodeOffset)
                | PackedColorLightQueue.encodeQueuePackedRGB(currentLevel)
                | (((long) ALL_DIRECTIONS_BITSET) << RGB_DIR_SHIFT));
    }

    @Override
    protected int calculateLightValue(final int worldX, final int worldY, final int worldZ, final int expect) {
        int level = expect & fullMask(expect) | this.tintedDirectAt(worldX, worldY, worldZ);
        if (level == WHITE || PackedColorLight.anyComponentGreater(level, expect)) {
            return level;
        }

        final int sectionOffset = this.chunkSectionIndexOffset;
        final Block centerBlock = this.getBlock(worldX, worldY, worldZ);
        final int rawOpacity = centerBlock.getLightOpacity();
        final int meta = this.getBlockMeta(worldX, worldY, worldZ);
        final boolean isSided = rawOpacity > 1 && FaceOcclusion.hasSidedTransparency(centerBlock);
        final int fixedAbsorption = isSided ? 0
                : floorAbsorption(TranslucencyRegistry.getPackedAbsorption(this.safeBlockAccess, centerBlock, meta, worldX, worldY, worldZ));

        for (final AxisDirection direction : AXIS_DIRECTIONS) {
            final int offX = worldX + direction.x;
            final int offY = worldY + direction.y;
            final int offZ = worldZ + direction.z;

            final int sectionIndex = (offX >> 4) + 5 * (offZ >> 4) + (5 * 5) * (offY >> 4) + sectionOffset;
            final int localIndex = (offX & 15) | ((offZ & 15) << 4) | ((offY & 15) << 8);

            final int neighbourRGB = this.getLightLevel(sectionIndex, localIndex);
            final int absorption = isSided ? FaceOcclusion.getDirectionalAbsorption(centerBlock, meta, rawOpacity, direction.ordinal()) : fixedAbsorption;
            final int attenuated = PackedColorLight.packedSubRGB(neighbourRGB, absorption);
            level = PackedColorLight.packedMax(attenuated, level);

            if (PackedColorLight.anyComponentGreater(level, expect)) {
                return level;
            }
        }

        return level;
    }

    @Override
    protected void processBlockPositionChanges(final Chunk chunk, final int chunkX, final int chunkZ, final IntOpenHashSet changedPositions) {
        this.changes(chunkX, chunkZ, changedPositions);
    }

    @Override
    protected void propagateBlockChanges(final Chunk atChunk, final int blockX, final int blockY, final int blockZ) {
        final IntOpenHashSet positions = this.singlePosition;
        positions.clear();
        positions.add(blockY << 8 | (blockZ & 15) << 4 | blockX & 15);
        this.changes(atChunk.xPosition, atChunk.zPosition, positions);
    }

    private void changes(final int chunkX, final int chunkZ, final IntOpenHashSet positions) {
        Arrays.fill(this.nullPropagationCheckCache, false);
        this.invalidateProfiles();
        this.rewriteNibbleCacheForSkylight();

        final int minBlockY = WorldUtil.getMinBlockY();
        final int maxBlockY = WorldUtil.getMaxBlockY();
        final int[] top = this.columnTop;
        final int[] bottom = this.columnBottom;
        Arrays.fill(top, Integer.MIN_VALUE);
        Arrays.fill(bottom, Integer.MAX_VALUE);
        IntIterator it = positions.iterator();
        while (it.hasNext()) {
            final int packed = it.nextInt();
            final int worldY = packed >> 8;
            if (worldY >= minBlockY && worldY <= maxBlockY) {
                top[packed & 255] = Math.max(top[packed & 255], worldY);
                bottom[packed & 255] = Math.min(bottom[packed & 255], worldY);
            }
        }

        for (int column = 0; column < 256; ++column) {
            if (top[column] != Integer.MIN_VALUE) {
                final int worldX = chunkX << 4 | column & 15;
                final int worldZ = chunkZ << 4 | column >> 4;
                this.direct(worldX, top[column], worldZ, true, true);
                this.decreaseColumn(worldX, top[column], bottom[column], worldZ, positions);
            }
        }

        this.applyDelayed();

        it = positions.iterator();
        while (it.hasNext()) {
            final int packed = it.nextInt();
            final int worldY = packed >> 8;
            if (worldY >= minBlockY && worldY <= maxBlockY) {
                this.lastPositionsProcessed++;
                this.checkBlock(chunkX << 4 | packed & 15, worldY, chunkZ << 4 | (packed >> 4) & 15);
            }
        }

        this.performLightDecrease();
    }

    private void applyDelayed() {
        final int decodeOffsetX = -this.encodeOffsetX;
        final int decodeOffsetY = -this.encodeOffsetY;
        final int decodeOffsetZ = -this.encodeOffsetZ;

        for (int i = 0, len = this.increaseQueueInitialLength; i < len; ++i) {
            final long queueValue = this.increaseQueue[i];
            final int posX = ((int) queueValue & 63) + decodeOffsetX;
            final int posZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int posY = (((int) queueValue >>> 12) & COORD_Y_MASK) + decodeOffsetY;
            this.setLightLevel(posX, posY, posZ, PackedColorLight.packedMax(this.getLightLevel(posX, posY, posZ), PackedColorLightQueue.decodeQueueRGB(queueValue)));
        }
        for (int i = 0, len = this.decreaseQueueInitialLength; i < len; ++i) {
            final long queueValue = this.decreaseQueue[i];
            final int posX = ((int) queueValue & 63) + decodeOffsetX;
            final int posZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int posY = (((int) queueValue >>> 12) & COORD_Y_MASK) + decodeOffsetY;
            final int mask = PackedColorLight.channelPresenceMask(PackedColorLightQueue.decodeQueueRGB(queueValue));
            this.setLightLevel(posX, posY, posZ, this.getLightLevel(posX, posY, posZ) & ~mask);
        }
    }

    private void direct(final int worldX, final int startY, final int worldZ, final boolean extrudeInitialised, final boolean delayLightSet) {
        final int slot = this.profileSlot(worldX, worldZ);
        if (slot < 0) {
            return;
        }
        final int[] profile = this.profilePool;
        final int end = this.profileOffset[slot] + this.profileLength[slot];
        int next = this.profileOffset[slot];
        int value = WHITE;
        for (; next < end && profile[next] > startY; next += 2) {
            value = profile[next + 1];
        }
        if (value == 0) {
            return;
        }

        this.checkNullSection(worldX >> 4, startY >> 4, worldZ >> 4, extrudeInitialised);

        final int encodeOffset = this.coordinateOffset;
        final long propagateDirection = AxisDirection.POSITIVE_Y.everythingButThisDirection;
        // WRITE, not a plain seed: the column's decrease may clear these cells before the increase reads them. A non-delayed column must start unlit.
        final long writeFlag = delayLightSet ? FLAG_WRITE_LEVEL : 0L;
        final boolean sided = this.profileSided[slot];
        for (int y = startY; y >= (this.minLightSection << 4); --y) {
            if ((y & 15) == 15) {
                this.checkNullSection(worldX >> 4, y >> 4, worldZ >> 4, extrudeInitialised);
            }
            for (; next < end && profile[next] >= y; next += 2) {
                value = profile[next + 1];
            }
            if (value == 0) {
                break;
            }

            final int sectionIndex = (worldX >> 4) + 5 * (worldZ >> 4) + (5 * 5) * (y >> 4) + this.chunkSectionIndexOffset;
            final int queued = this.increaseQueueInitialLength;
            this.appendToIncreaseQueue(encodeCoords(worldX, worldZ, y, encodeOffset)
                    | PackedColorLightQueue.encodeQueuePackedRGB(value)
                    | (propagateDirection << RGB_DIR_SHIFT)
                    | writeFlag
                    | (sided ? sidedFlag(this.getBlockIdFast(sectionIndex, worldX & 15, y & 15, worldZ & 15)) : 0L));

            if (this.nibbleCacheR[sectionIndex] == null) {
                if (this.increaseQueueInitialLength != queued) {
                    --this.increaseQueueInitialLength;
                }
                y &= ~15;
            } else if (!delayLightSet) {
                this.setLightLevel(worldX, y, worldZ, value);
            }
        }
    }

    /**
     * Removes stale light down the column without stopping at a block: old direct values can have any color, and a block that stops direct sky now may be a
     * replacement whose own notification is still queued, with the old light stored in and below it.
     */
    private void decreaseColumn(final int worldX, final int top, final int bottom, final int worldZ, final IntOpenHashSet positions) {
        final int slot = this.profileSlot(worldX, worldZ);
        if (slot < 0) {
            return;
        }
        final int[] profile = this.profilePool;
        final int end = this.profileOffset[slot] + this.profileLength[slot];
        int next = this.profileOffset[slot];
        int direct = WHITE;
        for (; next < end && profile[next] > top; next += 2) {
            direct = profile[next + 1];
        }
        if (direct == 0) {
            return;
        }
        final int encodeOffset = this.coordinateOffset;
        final long propagateDirection = AxisDirection.POSITIVE_Y.everythingButThisDirection;
        for (int y = top; y >= (this.minLightSection << 4); --y) {
            this.checkNullSection(worldX >> 4, y >> 4, worldZ >> 4, true);
            final int sectionIndex = (worldX >> 4) + 5 * (worldZ >> 4) + (5 * 5) * (y >> 4) + this.chunkSectionIndexOffset;
            if (this.nibbleCacheR[sectionIndex] == null) {
                y &= ~15;
                continue;
            }
            final boolean changed = y >= bottom && positions.contains(y << 8 | (worldZ & 15) << 4 | worldX & 15);
            final int current = this.getLightLevel(sectionIndex, (worldX & 15) | ((worldZ & 15) << 4) | ((y & 15) << 8));
            if (current == 0) {
                break;
            }
            for (; next < end && profile[next] >= y; next += 2) {
                direct = profile[next + 1];
            }
            final int stale = changed ? current : current & PackedColorLightQueue.channelMaskWhereGt(current, direct);
            if (stale == 0) {
                // Below every change, nothing here exceeds the new direct value, so the old column was no brighter from here down.
                if (y < bottom) {
                    break;
                }
                continue;
            }
            this.appendToDecreaseQueue(encodeCoords(worldX, worldZ, y, encodeOffset)
                    | PackedColorLightQueue.encodeQueuePackedRGB(stale)
                    | ((changed ? (long) ALL_DIRECTIONS_BITSET : propagateDirection) << RGB_DIR_SHIFT));
        }
    }

    @Override
    protected void lightChunk(final Chunk chunk, final boolean needsEdgeChecks) {
        this.rewriteNibbleCacheForSkylight();
        Arrays.fill(this.nullPropagationCheckCache, false);
        this.invalidateProfiles();

        final int chunkX = chunk.xPosition;
        final int chunkZ = chunk.zPosition;
        final ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();

        int highestNonEmptySection = this.maxSection;
        while (highestNonEmptySection >= this.minSection
            && (sections[highestNonEmptySection - this.minSection] == null
                || ((ExtendedSection) sections[highestNonEmptySection - this.minSection]).supernova$hasNoBlocks())) {
            this.checkNullSection(chunkX, highestNonEmptySection, chunkZ, false);

            for (final AxisDirection direction : ONLY_HORIZONTAL_DIRECTIONS) {
                final int neighbourX = chunkX + direction.x;
                final int neighbourZ = chunkZ + direction.z;
                final SWMRNibbleArray neighbourNibble = this.getNibbleFromCache(neighbourX, highestNonEmptySection, neighbourZ);
                if (neighbourNibble == null) continue;

                final int incX, incZ, startX, startZ;
                if (direction.x != 0) {
                    incX = 0;
                    incZ = 1;
                    startX = direction.x < 0 ? chunkX << 4 : chunkX << 4 | 15;
                    startZ = chunkZ << 4;
                } else {
                    incX = 1;
                    incZ = 0;
                    startZ = direction.z < 0 ? chunkZ << 4 : chunkZ << 4 | 15;
                    startX = chunkX << 4;
                }

                final int encodeOffset = this.coordinateOffset;
                final long propagateDir = 1L << direction.ordinal();

                for (int currY = highestNonEmptySection << 4, maxY = currY | 15; currY <= maxY; ++currY) {
                    for (int i = 0, currX = startX, currZ = startZ; i < 16; ++i, currX += incX, currZ += incZ) {
                        this.appendToIncreaseQueue(encodeCoords(currX, currZ, currY, encodeOffset) | PackedColorLightQueue.encodeQueuePackedRGB(WHITE) | (
                                propagateDir
                                        << RGB_DIR_SHIFT));
                    }
                }
            }

            --highestNonEmptySection;
        }

        if (highestNonEmptySection >= this.minSection) {
            final int minX = chunkX << 4;
            final int maxX = chunkX << 4 | 15;
            final int minZ = chunkZ << 4;
            final int maxZ = chunkZ << 4 | 15;
            final int startY = highestNonEmptySection << 4 | 15;
            for (int currZ = minZ; currZ <= maxZ; ++currZ) {
                for (int currX = minX; currX <= maxX; ++currX) {
                    this.direct(currX, startY + 1, currZ, false, false);
                }
            }
        }

        if (needsEdgeChecks) {
            this.performLightIncrease();
            for (int y = highestNonEmptySection; y >= this.minLightSection; --y) {
                this.checkNullSection(chunkX, y, chunkZ, false);
            }
            super.checkChunkEdges(chunk, this.minLightSection, highestNonEmptySection);
        } else {
            for (int y = highestNonEmptySection; y >= this.minLightSection; --y) {
                this.checkNullSection(chunkX, y, chunkZ, false);
            }
            this.propagateNeighbourLevels(chunk, this.minLightSection, highestNonEmptySection);
            this.performLightIncrease();
        }
    }

    @Override
    protected void performLightIncrease() {
        long[] queue = this.increaseQueue;
        int queueReadIndex = 0;
        int queueLength = this.increaseQueueInitialLength;
        this.increaseQueueInitialLength = 0;
        final int decodeOffsetX = -this.encodeOffsetX;
        final int decodeOffsetY = -this.encodeOffsetY;
        final int decodeOffsetZ = -this.encodeOffsetZ;
        final int encodeOffset = this.coordinateOffset;
        final int sectionOffset = this.chunkSectionIndexOffset;

        while (queueReadIndex < queueLength) {
            final long queueValue = queue[queueReadIndex++];

            final int posX = ((int) queueValue & 63) + decodeOffsetX;
            final int posZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int posY = (((int) queueValue >>> 12) & COORD_Y_MASK) + decodeOffsetY;
            int propagatedRGB = PackedColorLightQueue.decodeQueueRGB(queueValue);
            final AxisDirection[] checkDirections = OLD_CHECK_DIRECTIONS[(int) ((queueValue >>> RGB_DIR_SHIFT) & 63L)];

            final boolean checkSourceFaces = this.resolveSourceFaces(queueValue, posX, posY, posZ, sectionOffset);

            if ((queueValue & FLAG_RECHECK_LEVEL) != 0L) {
                // Per channel: a cell re-raised on one channel still owes its neighbours the others, and the raise propagates only away from its source.
                propagatedRGB &= ~PackedColorLight.channelPresenceMask(this.getLightLevel(posX, posY, posZ) ^ propagatedRGB);
                if (propagatedRGB == 0) {
                    continue;
                }
            } else if ((queueValue & FLAG_WRITE_LEVEL) != 0L) {
                propagatedRGB = PackedColorLight.packedMax(propagatedRGB, this.getLightLevel(posX, posY, posZ));
                this.setLightLevel(posX, posY, posZ, propagatedRGB);
            }

            for (final AxisDirection propagate : checkDirections) {
                if (checkSourceFaces && this.isSourceFaceSolid(propagate.ordinal())) continue;

                final int offX = posX + propagate.x;
                final int offY = posY + propagate.y;
                final int offZ = posZ + propagate.z;

                final int sectionIndex = (offX >> 4) + 5 * (offZ >> 4) + (5 * 5) * (offY >> 4) + sectionOffset;
                final int localIndex = (offX & 15) | ((offZ & 15) << 4) | ((offY & 15) << 8);

                // R, G and B nibbles are init'd and null'd together, so R alone answers.
                if (this.nibbleCacheR[sectionIndex] == null) {
                    continue;
                }

                final int currentRGB = this.getLightLevel(sectionIndex, localIndex);

                final Block destBlock = this.getBlockFast(sectionIndex, offX & 15, offY & 15, offZ & 15);
                final int destId = this.lastBlockId;
                final int absorption;
                if (destBlock == Blocks.air) {
                    absorption = MIN_ABSORPTION;
                } else {
                    final ExtendedBlockStorage section = this.sectionCache[sectionIndex];
                    final int destMeta = section != null ? section.getExtBlockMetadata(offX & 15, offY & 15, offZ & 15) : 0;
                    absorption = FaceOcclusion.resolveAbsorption(this.safeBlockAccess, destId, destBlock, destMeta, propagate.oppositeOrdinal, offX, offY, offZ);
                }

                final int targetRGB = PackedColorLight.packedSubRGB(propagatedRGB, absorption);
                if (!PackedColorLight.anyComponentGreater(targetRGB, currentRGB)) {
                    continue;
                }

                final int newRGB = PackedColorLight.packedMax(targetRGB, currentRGB);
                if (this.setLightLevelInCache(sectionIndex, localIndex, newRGB)) {
                    this.postLightUpdate(sectionIndex, localIndex);
                }

                if (PackedColorLight.maxComponent(newRGB) > 1) {
                    if (queueLength >= queue.length) {
                        if (queue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        queue = this.resizeIncreaseQueue();
                    }
                    queue[queueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                            | PackedColorLightQueue.encodeQueuePackedRGB(newRGB)
                            | (propagate.everythingButTheOppositeDirection << RGB_DIR_SHIFT)
                            | sidedFlag(destId);
                }
            }
        }
        this.lastBfsIncreaseTotal += queueLength;
    }

    @Override
    protected void performLightDecrease() {
        long[] queue = this.decreaseQueue;
        long[] increaseQueue = this.increaseQueue;
        int queueReadIndex = 0;
        int queueLength = this.decreaseQueueInitialLength;
        this.decreaseQueueInitialLength = 0;
        int increaseQueueLength = this.increaseQueueInitialLength;
        final int decodeOffsetX = -this.encodeOffsetX;
        final int decodeOffsetY = -this.encodeOffsetY;
        final int decodeOffsetZ = -this.encodeOffsetZ;
        final int encodeOffset = this.coordinateOffset;
        final int sectionOffset = this.chunkSectionIndexOffset;

        while (queueReadIndex < queueLength) {
            final long queueValue = queue[queueReadIndex++];

            final int posX = ((int) queueValue & 63) + decodeOffsetX;
            final int posZ = (((int) queueValue >>> 6) & 63) + decodeOffsetZ;
            final int posY = (((int) queueValue >>> 12) & COORD_Y_MASK) + decodeOffsetY;
            final int propagatedRGB = PackedColorLightQueue.decodeQueueRGB(queueValue);
            final AxisDirection[] checkDirections = OLD_CHECK_DIRECTIONS[(int) ((queueValue >>> RGB_DIR_SHIFT) & 63)];

            final boolean checkSourceFaces = this.resolveSourceFaces(queueValue, posX, posY, posZ, sectionOffset);

            for (final AxisDirection propagate : checkDirections) {
                if (checkSourceFaces && this.isSourceFaceSolid(propagate.ordinal())) continue;

                final int offX = posX + propagate.x;
                final int offY = posY + propagate.y;
                final int offZ = posZ + propagate.z;

                final int sectionIndex = (offX >> 4) + 5 * (offZ >> 4) + (5 * 5) * (offY >> 4) + sectionOffset;

                if (this.nibbleCacheR[sectionIndex] == null) {
                    continue;
                }

                final int localIndex = (offX & 15) | ((offZ & 15) << 4) | ((offY & 15) << 8);
                final int currentRGB = this.getLightLevel(sectionIndex, localIndex);
                if (currentRGB == 0) {
                    continue;
                }

                final Block block = this.getBlockFast(sectionIndex, offX & 15, offY & 15, offZ & 15);
                final int destId = this.lastBlockId;
                final int absorption;
                if (block == Blocks.air) {
                    absorption = MIN_ABSORPTION;
                } else {
                    final ExtendedBlockStorage section = this.sectionCache[sectionIndex];
                    final int destMeta = section != null ? section.getExtBlockMetadata(offX & 15, offY & 15, offZ & 15) : 0;
                    absorption = FaceOcclusion.resolveAbsorption(this.safeBlockAccess, destId, block, destMeta, propagate.oppositeOrdinal, offX, offY, offZ);
                }

                final int targetRGB = PackedColorLight.packedSubRGB(propagatedRGB, absorption);
                final long sFlag = sidedFlag(destId);

                final int keptMask = PackedColorLightQueue.channelMaskWhereGt(currentRGB, targetRGB);

                if (keptMask == PackedColorLight.ALL_CHANNELS) {
                    // Every channel has another source: re-propagate with RECHECK.
                    if (increaseQueueLength >= increaseQueue.length) {
                        if (increaseQueue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        increaseQueue = this.resizeIncreaseQueue();
                    }
                    increaseQueue[increaseQueueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                            | PackedColorLightQueue.encodeQueuePackedRGB(currentRGB)
                            | (((long) ALL_DIRECTIONS_BITSET) << RGB_DIR_SHIFT)
                            | FLAG_RECHECK_LEVEL
                            | sFlag;
                    continue;
                }

                final int keptRGB = currentRGB & keptMask;

                if (this.setLightLevelInCache(sectionIndex, localIndex, keptRGB)) {
                    this.postLightUpdate(sectionIndex, localIndex);
                }

                // A tinted direct cell is below 15, so the kept mask alone would not keep it lit.
                final int seedRGB = PackedColorLight.packedMax(keptRGB, this.tintedDirectAt(offX, offY, offZ));
                if (seedRGB != 0) {
                    if (increaseQueueLength >= increaseQueue.length) {
                        if (increaseQueue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        increaseQueue = this.resizeIncreaseQueue();
                    }
                    increaseQueue[increaseQueueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                            | PackedColorLightQueue.encodeQueuePackedRGB(seedRGB)
                            | (((long) ALL_DIRECTIONS_BITSET) << RGB_DIR_SHIFT)
                            | (seedRGB == keptRGB ? FLAG_RECHECK_LEVEL : FLAG_WRITE_LEVEL)
                            | sFlag;
                }

                // channelPresenceMask stops re-propagating channels a prior visit from another direction already zeroed.
                final int clearedMask = ~keptMask & PackedColorLight.ALL_CHANNELS;
                final int decreaseRGB = targetRGB & clearedMask & PackedColorLight.channelPresenceMask(currentRGB);
                if (PackedColorLight.anyNonZero(decreaseRGB)) {
                    if (queueLength >= queue.length) {
                        if (queue.length >= MAX_QUEUE_SIZE) {
                            this.queueOverflowed = true;
                            continue;
                        }
                        queue = this.resizeDecreaseQueue();
                    }
                    queue[queueLength++] = encodeCoords(offX, offZ, offY, encodeOffset)
                            | PackedColorLightQueue.encodeQueuePackedRGB(decreaseRGB)
                            | (propagate.everythingButTheOppositeDirection << RGB_DIR_SHIFT)
                            | sFlag;
                }
            }
        }

        this.lastBfsDecreaseTotal += queueLength;
        this.increaseQueueInitialLength = increaseQueueLength;
        this.performLightIncrease();
    }

}
