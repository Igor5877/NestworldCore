package net.nestworld.inspector.binding;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.sdk.model.Suggestion;
import net.nestworld.inspector.sdk.spi.SuggestionSource;

/**
 * INS-021 autocompletion through the game's own path: the client dispatcher parses the line with the connection's
 * {@code ClientSuggestionProvider}; arguments with server suggestions ({@code minecraft:ask_server}) send the standard
 * suggestions packet and the SERVER answers as the player, with the player's rights. Exactly what the chat screen does;
 * nothing is executed. Runs on the client thread. Limit: the vanilla provider keeps one pending server request, so a
 * chat completion typed at the same moment supersedes ours (the future then completes with the local part only).
 */
@OnlyIn(Dist.CLIENT)
final class ForgeSuggestions implements SuggestionSource {
    @Override
    public CompletableFuture<List<Suggestion>> suggest(String input, int cursor) {
        CompletableFuture<List<Suggestion>> out = new CompletableFuture<>();
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            try {
                ClientPacketListener c = mc.getConnection();
                if (c == null) { out.completeExceptionally(new IllegalStateException("not in a game")); return; }
                CommandDispatcher<SharedSuggestionProvider> d = c.getCommands();
                ParseResults<SharedSuggestionProvider> parse = d.parse(new StringReader(input), c.getSuggestionsProvider());
                d.getCompletionSuggestions(parse, Math.max(0, Math.min(input.length(), cursor))).whenComplete((s, x) -> {
                    if (x != null) { out.completeExceptionally(x); return; }
                    List<Suggestion> l = new ArrayList<>();
                    for (com.mojang.brigadier.suggestion.Suggestion su : s.getList()) {
                        l.add(new Suggestion(su.getRange().getStart(), su.getText(), su.getTooltip() == null ? null : su.getTooltip().getString()));
                    }
                    out.complete(l);
                });
            } catch (RuntimeException e) {
                out.completeExceptionally(e);
            }
        });
        return out;
    }
}
