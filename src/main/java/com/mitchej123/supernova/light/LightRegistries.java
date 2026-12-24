package com.mitchej123.supernova.light;

import com.mitchej123.supernova.api.ColoredLightSource;
import com.mitchej123.supernova.api.ColoredTranslucency;
import com.mitchej123.supernova.api.LightColorRegistry;
import com.mitchej123.supernova.api.TranslucencyRegistry;
import com.mitchej123.supernova.light.engine.FaceOcclusion;
import net.minecraft.block.Block;

import java.util.BitSet;

public final class LightRegistries {

    private static volatile BitSet META_AFFECTS_LIGHT = new BitSet();

    private LightRegistries() {}

    /** Rebuilds face tables and registries after block IDs change. */
    public static void rebuildAll() {
        FaceOcclusion.registerDefaults();
        rebuildCaches();
    }

    /** Rebuilds registries after config changes without rescanning faces. */
    public static void rebuildCaches() {
        LightColorRegistry.rebuildIdMappings();
        LightColorRegistry.buildCache();
        TranslucencyRegistry.rebuildIdMappings();
        TranslucencyRegistry.buildCache();
        rebuildMetaAffectsLight();
    }

    public static boolean metaAffectsLight(final int blockId) {
        return blockId >= 0 && META_AFFECTS_LIGHT.get(blockId);
    }

    public static boolean changesLight(final int oldId, final int oldMeta, final int newId, final int newMeta) {
        if (LightColorRegistry.isPositional(oldId) || LightColorRegistry.isPositional(newId)) return true;
        if (oldId == newId && oldMeta == newMeta) return false;
        final int absorption = TranslucencyRegistry.getPackedAbsorptionCached(oldId, oldMeta);
        if (absorption == -1 || absorption != TranslucencyRegistry.getPackedAbsorptionCached(newId, newMeta)) return true;
        final Block oldBlock = Block.getBlockById(oldId);
        final Block newBlock = Block.getBlockById(newId);
        return oldBlock.getLightOpacity() != newBlock.getLightOpacity() || oldBlock.getLightValue() != newBlock.getLightValue()
            || LightColorRegistry.getPackedEmissionCached(oldId, oldMeta) != LightColorRegistry.getPackedEmissionCached(newId, newMeta)
            || tintsDirectSky(oldId, oldBlock) != tintsDirectSky(newId, newBlock);
    }

    private static boolean tintsDirectSky(final int blockId, final Block block) {
        return block instanceof ColoredTranslucency || TranslucencyRegistry.hasExplicitEntry(blockId);
    }

    @SuppressWarnings("unchecked")
    private static void rebuildMetaAffectsLight() {
        final BitSet set = new BitSet();
        for (final Block block : (Iterable<Block>) Block.blockRegistry) {
            final int id = Block.getIdFromBlock(block);
            if (id < 0) continue;
            // Meta-sensitive, not merely registered: flowing lava and fire rewrite meta every tick behind static light, and fluids hold wildcard entries.
            if (LightColorRegistry.isMetaSensitive(id) || TranslucencyRegistry.isMetaSensitive(id)
                || block instanceof ColoredLightSource || block instanceof ColoredTranslucency
                || FaceOcclusion.hasSidedTransparency(id) || LightColorRegistry.isPositional(id)) {
                set.set(id);
            }
        }
        META_AFFECTS_LIGHT = set;
    }
}
