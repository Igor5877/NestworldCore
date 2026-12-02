package net.nestworld.modapi;

import java.util.EnumSet;
import java.util.Set;

/** <b>PLATFORM PROVIDER SPI — not part of the public Mod API.</b> NestWorld Core registers itself here once per JVM
 *  (mod construction); mods use {@link NestWorldApiVersion}. */
public final class PlatformRegistry {
    private static volatile String coreVersion;
    private static volatile Set<NestWorldApiVersion.Feature> features;

    private PlatformRegistry() {}

    public static synchronized void install(String coreVersion, Set<NestWorldApiVersion.Feature> features) {
        PlatformRegistry.features = features.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(features));
        PlatformRegistry.coreVersion = coreVersion == null ? "unknown" : coreVersion;
    }

    static String coreVersion() { return coreVersion; }

    static Set<NestWorldApiVersion.Feature> features() { return features; }
}
