package net.nestworld.addons;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ADDON-RECOMMEND-001: immutable, validated model of the addon catalog (docs/ADDON-RECOMMENDATIONS-DESIGN.md).
 * Parsing never throws for a bad single entry: the entry is dropped and counted, the rest of the catalog stays usable.
 * Links are accepted only for allowlisted hosts, so neither a tampered file nor a bad entry can push arbitrary URLs.
 */
public final class AddonCatalog {

    /** Hosts a catalog link may point to. Project pages only — file downloads are never offered. */
    static final Set<String> LINK_HOSTS = Set.of("modrinth.com", "www.modrinth.com", "curseforge.com", "www.curseforge.com",
            "legacy.curseforge.com", "github.com");
    /** GitHub links must stay inside the owner's account. */
    static final String GITHUB_PREFIX = "https://github.com/Igor5877/";

    public final int schema;
    public final Instant issued;
    public final Instant expires;
    public final List<Addon> addons;
    public final int droppedEntries;

    private AddonCatalog(int schema, Instant issued, Instant expires, List<Addon> addons, int dropped) {
        this.schema = schema;
        this.issued = issued;
        this.expires = expires;
        this.addons = addons;
        this.droppedEntries = dropped;
    }

    /** One compat addon (e.g. nestworld_compat_ae2) and every published version of it. */
    public record Addon(String addonModId, String name, String side, String kind, String forModId, String forModName,
                        String reasonUk, String reasonEn, Links links, List<Version> versions) {
        public String reason(boolean ukrainian) { return ukrainian ? reasonUk : reasonEn; }
    }

    public record Links(String modrinth, String curseforge, String github) {}

    /** One published addon version and what it needs. */
    public record Version(String version, int minCoreApi, int maxCoreApi, String forModRange, String sha256, String page) {
        boolean coreOk(int api) { return api >= minCoreApi && (maxCoreApi <= 0 || api <= maxCoreApi); }
        boolean modOk(String installedModVersion) { return inRange(forModRange, installedModVersion); }
    }

    public static AddonCatalog parse(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        int schema = root.has("schema") ? root.get("schema").getAsInt() : 0;
        if (schema != 1) throw new IllegalArgumentException("unsupported catalog schema " + schema);
        Instant issued = Instant.parse(str(root, "issued"));
        Instant expires = Instant.parse(str(root, "expires"));
        List<Addon> out = new ArrayList<>();
        int dropped = 0;
        JsonArray arr = root.getAsJsonArray("addons");
        for (JsonElement e : arr) {
            try {
                out.add(parseAddon(e.getAsJsonObject()));
            } catch (RuntimeException bad) {
                dropped++;
            }
        }
        return new AddonCatalog(schema, issued, expires, Collections.unmodifiableList(out), dropped);
    }

    private static Addon parseAddon(JsonObject o) {
        String side = str(o, "side");
        if (!"server".equals(side)) throw new IllegalArgumentException("compat addons are server-only");
        JsonObject l = o.getAsJsonObject("links");
        Links links = new Links(link(l, "modrinth"), link(l, "curseforge"), link(l, "github"));
        List<Version> versions = new ArrayList<>();
        for (JsonElement ve : o.getAsJsonArray("versions")) {
            JsonObject v = ve.getAsJsonObject();
            String range = str(v, "forModRange");
            if (!"*".equals(range)) parseRange(range);                       // validates the spec, throws if malformed
            versions.add(new Version(str(v, "version"), v.get("minCoreApi").getAsInt(),
                    v.has("maxCoreApi") ? v.get("maxCoreApi").getAsInt() : 0, range,
                    v.has("sha256") ? str(v, "sha256").toLowerCase(Locale.ROOT) : null, link(v, "page")));
        }
        if (versions.isEmpty()) throw new IllegalArgumentException("no versions");
        // newest first, so the first acceptable entry is the recommendation
        versions.sort((a, b) -> new DefaultArtifactVersion(b.version()).compareTo(new DefaultArtifactVersion(a.version())));
        return new Addon(str(o, "addonModId"), str(o, "name"), side, str(o, "kind"), str(o, "forModId"), str(o, "forModName"),
                str(o, "reasonUk"), str(o, "reasonEn"), links, Collections.unmodifiableList(versions));
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) throw new IllegalArgumentException("missing " + k);
        return e.getAsString();
    }

    /** Optional link: null when absent; an entry with a link to a non-allowlisted host is rejected as a whole. */
    private static String link(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return null;
        String s = o.get(k).getAsString();
        if (s.isBlank()) return null;
        URI u = URI.create(s);
        if (!"https".equals(u.getScheme()) || u.getHost() == null || !LINK_HOSTS.contains(u.getHost().toLowerCase(Locale.ROOT)))
            throw new IllegalArgumentException("link host not allowed: " + s);
        if (u.getHost().endsWith("github.com") && !s.startsWith(GITHUB_PREFIX))
            throw new IllegalArgumentException("github link outside the project account: " + s);
        String p = u.getPath() == null ? "" : u.getPath().toLowerCase(Locale.ROOT);
        if (p.endsWith(".jar") || p.contains("/releases/download/"))
            throw new IllegalArgumentException("direct file links are not allowed: " + s);
        return s;
    }

    static VersionRange parseRange(String spec) {
        try {
            return VersionRange.createFromVersionSpec(spec);
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalArgumentException("bad version range " + spec, e);
        }
    }

    static boolean inRange(String spec, String version) {
        if ("*".equals(spec)) return true;
        ArtifactVersion v = new DefaultArtifactVersion(version);
        return parseRange(spec).containsVersion(v);
    }
}
