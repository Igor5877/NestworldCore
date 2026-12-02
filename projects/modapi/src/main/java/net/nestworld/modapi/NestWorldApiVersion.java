package net.nestworld.modapi;

import java.util.Set;

/**
 * Which Mod API you compiled against, which platform you run on, and which features the platform backs
 * (docs/MODAPI_OVERVIEW.md, docs/PACKAGING.md "Versioning").
 *
 * <pre>
 * Threading: any thread, any time (also during mod construction). Never throws.
 * API_VERSION: semantic version of this artifact (MAJOR breaks, MINOR adds, PATCH fixes), independent of the Core build
 *   number; equals the Maven version of net.nestworld:nestworld-mod-api-forge-1.20.1 and of the provider mod
 *   nestworld_modapi (checked at build time).
 * platform(): NESTWORLD once NestWorld Core has constructed its mod (it registers itself before any other mod's
 *   common setup); STOCK_FORGE otherwise. During your own mod CONSTRUCTOR the answer may still be STOCK_FORGE on a
 *   NestWorld server (construction order is not guaranteed) — ask again in FMLCommonSetupEvent or later.
 * nestworldBacked(f): true when the platform implements feature f with NestWorld semantics. Every facade also works
 *   when it is false (stock-Forge semantics, documented per facade).
 * </pre>
 */
public final class NestWorldApiVersion {
    /** Semantic version of this Mod API artifact. */
    public static final String API_VERSION = "1.1.0";

    public enum Platform { NESTWORLD, STOCK_FORGE }

    /** Features listed in docs/MODAPI_OVERVIEW.md. */
    public enum Feature { ENTITY_VELOCITY, INVENTORY_SET_SLOT, EXECUTION_DOMAINS, KEYED_DOMAINS, PINS, REPORT_SECTIONS, ITEM_JOURNAL }

    private NestWorldApiVersion() {}

    public static Platform platform() {
        return PlatformRegistry.coreVersion() != null ? Platform.NESTWORLD : Platform.STOCK_FORGE;
    }

    /** NestWorld Core version string, "" on stock Forge. */
    public static String coreVersion() {
        String v = PlatformRegistry.coreVersion();
        return v == null ? "" : v;
    }

    public static boolean nestworldBacked(Feature f) {
        Set<Feature> s = PlatformRegistry.features();
        return s != null && s.contains(f);
    }
}
