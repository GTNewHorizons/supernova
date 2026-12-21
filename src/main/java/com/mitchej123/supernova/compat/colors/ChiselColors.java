package com.mitchej123.supernova.compat.colors;

import com.mitchej123.supernova.Supernova;
import com.mitchej123.supernova.api.LightColorRegistry;
import com.mitchej123.supernova.api.LightColors;
import com.mitchej123.supernova.api.TranslucencyRegistry;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.block.Block;

/**
 * Chisel -- decorative blocks, torches, jack-o-lanterns, and dye-colored circuits.
 */
public final class ChiselColors {

    private static final String MOD = "chisel";
    private static final String[] GLASS_COLORS = { "white", "orange", "magenta", "lightblue", "yellow", "lime", "pink", "gray", "lightgray", "cyan",
        "purple", "blue", "brown", "green", "red", "black" };

    public static void register() {
        int count = 0;

        // Uniform blocks
        count += ColorRegistrationHelper.registerBlock(MOD, "glowstone", LightColors.GOLDEN);
        count += ColorRegistrationHelper.registerBlock(MOD, "lavastone", 14, 8, 0);
        count += ColorRegistrationHelper.registerBlock(MOD, "froglight", LightColors.GOLDEN);
        count += ColorRegistrationHelper.registerBlock(MOD, "holystone", 3, 3, 3);
        count += ColorRegistrationHelper.registerBlock(MOD, "beacon", LightColors.DYE_WHITE);

        // Torch variants (torch1 through torch10)
        for (int i = 1; i <= 10; i++) {
            count += ColorRegistrationHelper.registerBlock(MOD, "torch" + i, LightColors.WARM_AMBER);
        }

        // Jack-o-lantern variants (jackolantern1 through jackolantern16)
        for (int i = 1; i <= 16; i++) {
            count += ColorRegistrationHelper.registerBlock(MOD, "jackolantern" + i, 15, 13, 11);
        }

        // Per-meta: lantern (6 variants)
        Block lantern = GameRegistry.findBlock(MOD, "lantern");
        if (lantern != null) {
            LightColorRegistry.register(lantern, 0, 15, 12, 5);
            LightColorRegistry.register(lantern, 1, LightColors.GOLDEN);
            LightColorRegistry.register(lantern, 2, LightColors.DYE_RED);
            LightColorRegistry.register(lantern, 3, LightColors.BRIGHT_CYAN);
            LightColorRegistry.register(lantern, 4, 7, 0, 7);
            LightColorRegistry.register(lantern, 5, LightColors.DYE_PURPLE);
            count += 6;
        }

        // Per-meta: dye-colored dim blocks (16 metas, dye order -> wool remap)
        count += ColorRegistrationHelper.registerDyeRemapped(MOD, "futuraCircuit", LightColors.DIM_DYE_PALETTE);
        count += ColorRegistrationHelper.registerDyeRemapped(MOD, "hexPlating", LightColors.DIM_DYE_PALETTE);
        count += ColorRegistrationHelper.registerDyeRemapped(MOD, "hexLargePlating", LightColors.DIM_DYE_PALETTE);

        if (count > 0) {
            Supernova.LOG.info("Registered {} Chisel light colors", count);
        }

        int filters = 0;
        // Chisel packs 4 colors of 4 textures into each glass block and 2 of 8 into each pane block, named after the first color, so a meta is not a dye index.
        for (int color = 0; color < 16; color += 4) {
            filters += registerDyedGlass("stained_glass_" + GLASS_COLORS[color], color, 4);
        }
        for (int color = 0; color < 16; color += 2) {
            filters += registerDyedGlass("stained_glass_pane_" + GLASS_COLORS[color], color, 8);
        }
        filters += registerDyedGlass("stained_glass_forestry", 0, 1);
        if (filters > 0) {
            Supernova.LOG.info("Registered {} Chisel glass filters", filters);
        }
    }

    private static int registerDyedGlass(String name, int firstColor, int texturesPerColor) {
        final Block block = GameRegistry.findBlock(MOD, name);
        if (block == null) return 0;
        for (int meta = 0; meta < 16; meta++) {
            TranslucencyRegistry.registerTransmittance(block, meta, LightColors.BRIGHT_DYE_PALETTE[firstColor + meta / texturesPerColor]);
        }
        return 16;
    }

    private ChiselColors() {}
}
