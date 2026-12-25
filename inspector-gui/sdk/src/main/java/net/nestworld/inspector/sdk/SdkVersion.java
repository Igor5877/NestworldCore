package net.nestworld.inspector.sdk;

/** Version facts of this SDK. */
public final class SdkVersion {
    private SdkVersion() {}

    /** SDK version (semantic: a MAJOR bump breaks GUI code, MINOR adds). */
    public static final String VERSION = "0.4.0";
    /** Inspector protocol range the NetworkProvider speaks (Core protocol v1, v2 and v3; v3 preferred, fallback v2). */
    public static final int PROTOCOL_MIN = 1, PROTOCOL_MAX = 3;
    /** Command documentation metadata schema understood. */
    public static final int COMMAND_DOCS_SCHEMA = 1;
}
