package net.nestworld.modapi.diagnostics;

/**
 * <b>PLATFORM PROVIDER SPI — not part of the public Mod API.</b> Holds the Core's {@link ReportBackend} and
 * {@link JournalBackend}. Installed once per JVM by NestWorld Core when the Core mod is constructed (both Core
 * registries are JVM-wide). Section registrations made before the install are replayed by it.
 */
public final class DiagnosticsBackendRegistry {
    private static volatile ReportBackend reports;
    private static volatile JournalBackend journal;
    private static volatile Object token;

    private DiagnosticsBackendRegistry() {}

    public static synchronized void install(Object owner, ReportBackend r, JournalBackend j) {
        reports = r;
        journal = j;
        token = owner;
        NestWorldReports.replayPending(r);
    }

    public static synchronized void uninstall(Object owner) {
        if (token == owner) {
            reports = null;
            journal = null;
            token = null;
        }
    }

    public static ReportBackend reports() { return reports; }

    public static JournalBackend journal() { return journal; }
}
