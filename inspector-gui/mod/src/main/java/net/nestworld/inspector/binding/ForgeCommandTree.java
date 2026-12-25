package net.nestworld.inspector.binding;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.synchronization.ArgumentTypeInfo;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import net.minecraft.commands.synchronization.SuggestionProviders;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.sdk.commands.ArgumentSpec;
import net.nestworld.inspector.sdk.commands.ArgumentCatalog;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.commands.CommandTreeBuilder;
import net.nestworld.inspector.sdk.commands.NodeKind;
import net.nestworld.inspector.sdk.commands.TreeRevisions;
import net.nestworld.inspector.sdk.model.Source;
import net.nestworld.inspector.sdk.spi.CommandTreeSource;

/**
 * The command tree the GAME synced (vanilla commands packet → the client's own dispatcher) as an SDK
 * {@link CommandTree}. Change detection is one reference comparison per client tick (the client replaces its
 * dispatcher object when a new tree arrives: join, op change, /reload, module registration); the tree is converted
 * only then — never traversed per tick. Revisions follow {@link TreeRevisions}: a new revision only when the visible
 * set changed or a new session began (an identical re-sent tree, e.g. /reload without changes, wakes nobody).
 */
@OnlyIn(Dist.CLIENT)
final class ForgeCommandTree implements CommandTreeSource {
    private final CopyOnWriteArrayList<Consumer<CommandTree>> listeners = new CopyOnWriteArrayList<>();
    private Object lastDispatcher;
    private final TreeRevisions revisions = new TreeRevisions();
    private volatile CommandTree current;

    @Override
    public CommandTree current() { return current; }

    @Override
    public void onChange(Consumer<CommandTree> l) { listeners.add(l); }

    /** Client thread, every tick: O(1) unless the game replaced its dispatcher. */
    void tick() {
        ClientPacketListener c = Minecraft.getInstance().getConnection();
        Object d = c == null ? null : c.getCommands();
        if (d == lastDispatcher) return;
        lastDispatcher = d;
        if (d == null) {
            current = null;
            return;
        }
        @SuppressWarnings("unchecked")
        TreeRevisions.Accepted a = revisions.accept(convert((CommandDispatcher<SharedSuggestionProvider>) d, 0));
        current = a.tree();
        if (!a.changed()) return;
        for (Consumer<CommandTree> l : listeners) l.accept(a.tree());
    }

    /** New session (login / logout): the next tree gets a new revision even if identical. */
    void reset() {
        lastDispatcher = null;
        current = null;
        revisions.newSession();
    }

    static CommandTree convert(CommandDispatcher<SharedSuggestionProvider> d, long revision) {
        CommandTreeBuilder b = new CommandTreeBuilder();
        Map<CommandNode<SharedSuggestionProvider>, Integer> ids = new IdentityHashMap<>();
        ids.put(d.getRoot(), b.root());
        List<CommandNode<SharedSuggestionProvider>> order = new ArrayList<>();
        order.add(d.getRoot());
        // pass 1: every node gets an index (breadth first, identity based → cycles via redirects are fine)
        for (int i = 0; i < order.size(); i++) {
            CommandNode<SharedSuggestionProvider> n = order.get(i);
            for (CommandNode<SharedSuggestionProvider> c : n.getChildren()) {
                if (ids.containsKey(c)) continue;
                ids.put(c, b.detached(c instanceof LiteralCommandNode ? NodeKind.LITERAL : NodeKind.ARGUMENT, c.getName(), c.getCommand() != null,
                        c instanceof ArgumentCommandNode<SharedSuggestionProvider, ?> a ? spec(a, b) : null));
                order.add(c);
            }
            CommandNode<SharedSuggestionProvider> r = n.getRedirect();
            if (r != null && !ids.containsKey(r)) {
                ids.put(r, b.detached(r instanceof LiteralCommandNode ? NodeKind.LITERAL : NodeKind.ARGUMENT, r.getName(), r.getCommand() != null,
                        r instanceof ArgumentCommandNode<SharedSuggestionProvider, ?> a ? spec(a, b) : null));
                order.add(r);
            }
        }
        // pass 2: edges
        for (CommandNode<SharedSuggestionProvider> n : order) {
            int id = ids.get(n);
            for (CommandNode<SharedSuggestionProvider> c : n.getChildren()) b.link(id, ids.get(c));
            if (n.getRedirect() != null) b.redirect(id, ids.get(n.getRedirect()));
        }
        return b.build(revision, Source.CLIENT);
    }

    private static ArgumentSpec spec(ArgumentCommandNode<SharedSuggestionProvider, ?> a, CommandTreeBuilder b) {
        ArgumentType<?> type = a.getType();
        String parser;
        Map<String, String> props = new LinkedHashMap<>();
        try {
            ArgumentTypeInfo<?, ?> info = ArgumentTypeInfos.byClass(type);
            ResourceLocation key = BuiltInRegistries.COMMAND_ARGUMENT_TYPE.getKey(info);
            parser = key == null ? "?" + type.getClass().getName() : key.toString();
            JsonObject j = new JsonObject();
            serialize(type, j);
            for (Map.Entry<String, JsonElement> e : j.entrySet()) {
                if (!e.getValue().isJsonPrimitive()) continue;
                String v = e.getValue().getAsString();
                switch (parser + "/" + e.getKey()) {
                    case "brigadier:string/type" -> props.put("mode", v);
                    case "minecraft:entity/amount" -> props.put("single", Boolean.toString("single".equals(v)));
                    case "minecraft:entity/type" -> props.put("playersOnly", Boolean.toString("players".equals(v)));
                    default -> props.put(e.getKey(), v);
                }
            }
        } catch (RuntimeException e) {
            parser = "?" + type.getClass().getName();
            b.limit("argument type not resolvable: " + type.getClass().getName());
        }
        String sugg = null;
        if (a.getCustomSuggestions() != null) {
            try {
                ResourceLocation s = SuggestionProviders.getName(a.getCustomSuggestions());
                sugg = s == null ? null : s.toString();
            } catch (RuntimeException e) {
                sugg = null;
            }
        }
        return new ArgumentSpec(parser, ArgumentCatalog.kindOf(parser, props), props, sugg);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void serialize(ArgumentType type, JsonObject j) {
        ArgumentTypeInfo.Template t = ArgumentTypeInfos.unpack(type);
        ((ArgumentTypeInfo) t.type()).serializeToJson(t, j);
    }
}
