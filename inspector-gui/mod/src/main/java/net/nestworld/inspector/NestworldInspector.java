package net.nestworld.inspector;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkConstants;
import org.slf4j.Logger;

/**
 * NestWorld Inspector — CLIENT-ONLY admin mod for NestWorld Core (owner decisions 2026-11-30). The server side is part
 * of the Core. Optional on both sides: DisplayTest IGNORESERVERONLY (no version check against the server) and the
 * channel accepts "absent"; on a dedicated server this mod does nothing and loads no client class.
 */
@Mod(NestworldInspector.MODID)
public final class NestworldInspector {
    public static final String MODID = "nestworld_inspector";
    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();

    public NestworldInspector() {
        ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(() -> NetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true));
        if (FMLEnvironment.dist == Dist.CLIENT) {
            var modBus = FMLJavaModLoadingContext.get().getModEventBus();
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> net.nestworld.inspector.client.ClientInspector.init(modBus));
            // SDK binding (Inspector 2.0): independent of the screens; GUI code gets the data via InspectorClient.get()
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> net.nestworld.inspector.binding.InspectorClient::init);
        } else {
            LOG.info("[nestworld_inspector] client-only mod: inactive on a dedicated server (the server side is part of NestWorld Core)");
        }
    }
}
