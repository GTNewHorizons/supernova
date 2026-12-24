package com.mitchej123.supernova;

import com.mitchej123.supernova.config.BlockColorConfig;
import com.mitchej123.supernova.config.BlockTranslucencyConfig;
import com.mitchej123.supernova.config.DefaultColors;
import com.mitchej123.supernova.config.DefaultTranslucency;
import com.mitchej123.supernova.core.SupernovaCore;
import com.mitchej123.supernova.light.LightRegistries;
import com.mitchej123.supernova.light.LightRegistryDiagnostics;
import com.mitchej123.supernova.light.WorldLightManager;
import com.mitchej123.supernova.storage.SupernovaDataManager;
import com.mitchej123.supernova.storage.SupernovaSkyDataManager;
import com.mitchej123.supernova.world.SupernovaWorld;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.world.World;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;

import java.io.File;

public class CommonProxy {

    File configDir;

    public void preInit(FMLPreInitializationEvent event) {
        Supernova.LOG.info("Supernova " + Tags.VERSION + " loading");
        this.configDir = event.getModConfigurationDirectory();
    }

    public void init(FMLInitializationEvent event) {
        if (SupernovaCore.CHUNKAPI_PRESENT) {
            SupernovaDataManager.register();
            SupernovaSkyDataManager.register();
        }
        DefaultColors.register();
        DefaultTranslucency.register();
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance().bus().register(this);
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;

        for (final World world : DimensionManager.getWorlds()) {
            final WorldLightManager iface = ((SupernovaWorld) world).supernova$lightManagerIfPresent();
            if (iface != null) iface.releaseHeldChanges();
        }
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        ((SupernovaWorld) event.world).supernova$shutdown();
    }

    public void postInit(FMLPostInitializationEvent event) {
        DefaultColors.registerModded();
        BlockColorConfig.load(this.configDir);
        BlockTranslucencyConfig.load(this.configDir);
        LightRegistryDiagnostics.dumpUnregistered(this.configDir);
        LightRegistries.rebuildAll();
    }
}
