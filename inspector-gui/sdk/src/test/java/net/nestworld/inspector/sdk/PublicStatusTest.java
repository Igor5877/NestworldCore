package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.network.Nbt;
import net.nestworld.inspector.sdk.knowledge.KnowledgePack;
import net.nestworld.inspector.sdk.knowledge.KnowledgeStore;
import net.nestworld.inspector.sdk.model.*;
import org.junit.jupiter.api.Test;

/** What a player may know: four values with owner switches, and the player articles (owner decision 2026-12-23). */
class PublicStatusTest {
    static final Set<String> PLAYER_ARTICLES = Set.of("core.player-quarantine", "core.player-sleep", "core.player-slow", "core.player-report");
    static final List<String> TECHNICAL = List.of("core.tps-mspt", "core.regions", "core.pins", "core.quarantine", "core.maindeps", "core.command-risk");

    private final List<AutoCloseable> open = new java.util.ArrayList<>();

    @org.junit.jupiter.api.AfterEach
    void close() throws Exception { for (AutoCloseable c : open) c.close(); }

    static Map<String, Object> pub(Object... kv) { return FakeCoreServer.map(kv); }

    FakeCoreServer player() { FakeCoreServer s = new FakeCoreServer(); s.serverMax = 3; s.op = 0; open.add(s::close); return s; }

    Inspector facade(net.nestworld.inspector.sdk.spi.InspectorProvider p) { Inspector i = Inspector.create(p, Runnable::run); open.add(i::close); return i; }

    Inspector network(FakeCoreServer srv) {
        net.nestworld.inspector.sdk.network.NetworkProvider np = new net.nestworld.inspector.sdk.network.NetworkProvider(srv,
                new net.nestworld.inspector.sdk.network.NetworkProvider.Options());
        Inspector i = facade(np);
        np.onJoin("test-server", "minecraft:overworld", true);
        T.waitFor(() -> i.connection().status() == ConnectionState.Status.READY, "READY");
        return i;
    }

    DemoProvider demo() { return new DemoProvider(); }

    @Test
    void networkMapsValuesSwitchesAndReasons() {
        FakeCoreServer srv = player();
        Inspector in = network(srv);
        PublicStatus s = T.get(in.server().getPublicStatus()).value();
        assertEquals(20, s.tps().value());
        assertEquals(35, s.pingMs().value());
        assertEquals(3, s.visiblePlayers().value());
        assertTrue(s.off().isEmpty() && s.unavailable().isEmpty(), s.toString());
        assertEquals(3, T.get(in.server().getOverview()).value().playerCount(), "overview of a player: visible players");
        assertTrue(T.get(in.server().getOverview()).value().players().isEmpty());

        srv.custom.put("core.public", a -> pub("mspt", 9f, "off", Nbt.NbtList.ofStrings(List.of("tps", "ping")),
                "unavailable", pub("players", "cannot be determined on this server")));
        s = T.get(in.server().getPublicStatus()).value();
        assertFalse(s.tps().isKnown());
        assertTrue(s.isOff("tps") && s.isOff("ping") && !s.isOff("players"));
        assertFalse(s.visiblePlayers().isKnown(), "unknown, not 0");
        assertEquals("cannot be determined on this server", s.unavailable().get("players"));
        assertEquals(-1, T.get(in.server().getOverview()).value().playerCount(), "unknown, not 0");
    }

    @Test
    void theTotalOfAnOlderCoreIsNotTakenForVisiblePlayers() {
        FakeCoreServer srv = player();
        srv.custom.put("core.public", a -> pub("tps", 20f, "mspt", 9f, "playerCount", 7));
        PublicStatus s = T.get(network(srv).server().getPublicStatus()).value();
        assertFalse(s.visiblePlayers().isKnown());
        assertTrue(s.unavailable().containsKey("players") && s.unavailable().containsKey("ping"), s.toString());
    }

    @Test
    void demoSwitchesBindPlayersOnly() {
        DemoProvider d = demo();
        Inspector in = facade(d);
        int all = T.get(in.server().getOverview()).value().playerCount();
        d.controls().profile(Profile.PLAYER);
        PublicStatus s = T.get(in.server().getPublicStatus()).value();
        assertTrue(s.tps().isKnown() && s.mspt().isKnown() && s.pingMs().isKnown());
        assertEquals(all - 1, s.visiblePlayers().value(), "a hidden player is not counted");
        assertEquals(Set.of("core.tick.tps", "core.tick.mspt"), Set.copyOf(T.get(in.server().getMetrics()).value().stream().map(MetricInfo::id).toList()));
        for (String v : List.of("tps", "mspt", "ping", "players")) d.controls().publicValue(v, false);
        s = T.get(in.server().getPublicStatus()).value();
        assertEquals(Set.of("tps", "mspt", "ping", "players"), s.off());
        assertFalse(s.tps().isKnown() || s.mspt().isKnown() || s.pingMs().isKnown() || s.visiblePlayers().isKnown());
        assertTrue(T.get(in.server().getMetrics()).value().isEmpty());
        assertFalse(T.get(in.server().getOverview()).value().tps().isKnown());
        d.controls().profile(Profile.ADMINISTRATOR);
        assertTrue(T.get(in.server().getPublicStatus()).value().tps().isKnown(), "staff is not bound by the switches");
    }

    @Test
    void playersReadOnlyThePlayerArticles() {
        DemoProvider d = demo();
        for (Inspector in : List.of(facade(d), network(player()))) {
            d.controls().profile(Profile.PLAYER);
            for (String loc : List.of("uk_ua", "en_us")) {
                Set<String> found = new java.util.TreeSet<>();
                for (ArticleSummary a : T.get(in.knowledge().search("", loc)).value()) found.add(a.id());
                assertEquals(new java.util.TreeSet<>(PLAYER_ARTICLES), found);
                for (String id : PLAYER_ARTICLES) assertEquals(loc, T.get(in.knowledge().getArticle(id, loc)).value().locale());
                for (String id : TECHNICAL) assertFalse(T.get(in.knowledge().getArticle(id, loc)).availability().hasValue(), id);
                assertEquals(List.of("player-help"), T.get(in.knowledge().getCategories(loc)).value().stream().map(KnowledgeCategory::id).toList());
            }
        }
    }

    @Test
    void playerArticlesNameNoInternals() {
        KnowledgePack p = KnowledgeStore.builtInCorePack().pack();
        for (String id : p.articleIds()) assertEquals(PLAYER_ARTICLES.contains(id) ? "PLAYER" : "ADMINISTRATOR", p.articleAudience(id), id);
        // ids of articles and metrics are references, not text shown to a player
        Pattern bad = Pattern.compile("(?iu)thread|region|\\bpins?\\b|mixin|class|java|config|\\.toml|/[a-z]|\\bflag|\\bmain\\b|executor|chunk|потік|потоц|потоків|регіон|пін[ау]?\\b(?<!пінг)|прапор|чанк|конфіг|клас");
        for (String id : PLAYER_ARTICLES) {
            for (String loc : List.of("uk_ua", "en_us")) {
                Article a = KnowledgeStore.withBuiltIn(null).article(id, loc);
                String text = a.title() + " " + a.summary() + " " + a.blocks().toString().replaceAll("(article|metricId)=[a-z.-]+", "")
                        .replaceAll("\\b(Text|Steps|Link|Table|Metric)\\[", "");
                java.util.regex.Matcher m = bad.matcher(text);
                assertFalse(m.find(), () -> id + " " + loc + ": '" + m.group() + "'");
            }
        }
        assertTrue(p.visibleEntries(a -> a.equals("PLAYER")).stream().noneMatch(e -> e.kind().equals("command") || e.kind().equals("image")), "no command docs for players");
    }
}
