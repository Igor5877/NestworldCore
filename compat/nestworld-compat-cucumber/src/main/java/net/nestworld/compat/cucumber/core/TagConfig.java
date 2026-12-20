package net.nestworld.compat.cucumber.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.internal.bind.TypeAdapters;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Immutable, strictly parsed cucumber-tags.json. Pure Java + Gson (no Minecraft), unit-tested.
 * <p>Semantics kept distinct: the string {@code "null"} and the empty string mean "not chosen yet, compute from the tag"
 * (exactly as Cucumber 7.0.16 treats both); a JSON {@code null} value is NOT a choice and is preserved untouched (Cucumber
 * would throw on it); any other string is a manual mapping. {@code __comment} and unknown fields are preserved in order.
 */
public final class TagConfig {
    public static final String COMMENT_KEY = "__comment";
    public static final String COMMENT = "Instructions: https://blakesmods.com/docs/cucumber/tags-config";
    /** Same Gson settings as Cucumber's TagMapper, so a file we write is byte-identical to what Cucumber writes. */
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern RL = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public enum Kind { UNSET_NULL_STRING, UNSET_EMPTY, MANUAL, JSON_NULL, INVALID }

    private final LinkedHashMap<String, JsonElement> entries;
    private final List<String> warnings;

    private TagConfig(LinkedHashMap<String, JsonElement> entries, List<String> warnings) {
        this.entries = entries;
        this.warnings = Collections.unmodifiableList(warnings);
    }

    public static TagConfig empty() {
        LinkedHashMap<String, JsonElement> m = new LinkedHashMap<>();
        m.put(COMMENT_KEY, new JsonPrimitive(COMMENT));
        return new TagConfig(m, new ArrayList<>());
    }

    public static final class ParseException extends Exception {
        public ParseException(String msg) { super(msg); }
    }

    /** Strict: UTF-8 without malformed bytes, exactly one JSON object, no duplicate keys, nothing after the object. */
    public static TagConfig parse(byte[] bytes) throws ParseException {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ParseException("not valid UTF-8: " + e);
        }
        LinkedHashMap<String, JsonElement> m = new LinkedHashMap<>();
        List<String> warn = new ArrayList<>();
        try (JsonReader r = new JsonReader(new StringReader(text))) {
            r.setLenient(false);
            if (r.peek() != JsonToken.BEGIN_OBJECT) throw new ParseException("top level is " + r.peek() + ", expected an object");
            r.beginObject();
            while (r.hasNext()) {
                String k = r.nextName();
                if (m.containsKey(k)) throw new ParseException("duplicate key '" + k + "' at " + r.getPath());
                JsonElement v;
                if (r.peek() == JsonToken.STRING) v = new JsonPrimitive(r.nextString());
                else if (r.peek() == JsonToken.NULL) { r.nextNull(); v = JsonNull.INSTANCE; }
                else v = TypeAdapters.JSON_ELEMENT.read(r);
                m.put(k, v);
            }
            r.endObject();
            if (r.peek() != JsonToken.END_DOCUMENT) throw new ParseException("data after the closing brace at " + r.getPath());
        } catch (ParseException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new ParseException(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        for (Map.Entry<String, JsonElement> e : m.entrySet()) {
            if (COMMENT_KEY.equalsIgnoreCase(e.getKey())) continue;
            if (!RL.matcher(e.getKey()).matches()) warn.add("key '" + e.getKey() + "' is not a valid tag id");
            Kind k = kindOf(e.getValue());
            if (k == Kind.JSON_NULL) warn.add("'" + e.getKey() + "' has JSON null (kept, treated as unset, never overwritten)");
            if (k == Kind.INVALID) warn.add("'" + e.getKey() + "' has an invalid value " + e.getValue() + " (kept, never overwritten)");
        }
        return new TagConfig(m, warn);
    }

    static Kind kindOf(JsonElement v) {
        if (v == null || v.isJsonNull()) return Kind.JSON_NULL;
        if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) return Kind.INVALID;
        String s = v.getAsString();
        if (s.isEmpty()) return Kind.UNSET_EMPTY;
        if ("null".equalsIgnoreCase(s)) return Kind.UNSET_NULL_STRING;
        return RL.matcher(s).matches() ? Kind.MANUAL : Kind.INVALID;
    }

    /** null when the key is absent. */
    public Kind kind(String tag) {
        return entries.containsKey(tag) ? kindOf(entries.get(tag)) : null;
    }

    /** The manual item id, or null when the entry is not a manual mapping. */
    public String manual(String tag) {
        return kind(tag) == Kind.MANUAL ? entries.get(tag).getAsString() : null;
    }

    public String rawString(String tag) {
        JsonElement v = entries.get(tag);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() ? v.getAsString() : null;
    }

    public boolean has(String tag) { return entries.containsKey(tag); }
    public int size() { return entries.size(); }
    public List<String> warnings() { return warnings; }
    public java.util.Set<String> keys() { return Collections.unmodifiableSet(entries.keySet()); }

    /**
     * Returns a config with the given decisions applied, or {@code this} when nothing changes semantically.
     * FILL (value for an absent / "null" / "" entry) is applied only while the entry is still unset; REFRESH (a manual id
     * whose item does not exist, autoRefreshTagOptions=true) only while the entry still holds the expected old id.
     * Manual mappings, JSON null and invalid entries are never overwritten.
     */
    public TagConfig with(Map<String, Decision> decisions) {
        LinkedHashMap<String, JsonElement> m = new LinkedHashMap<>(entries);
        boolean changed = false;
        for (Map.Entry<String, Decision> e : decisions.entrySet()) {
            String tag = e.getKey();
            Decision d = e.getValue();
            Kind k = kind(tag);
            boolean apply;
            if (d.refreshOf() == null) apply = k == null || k == Kind.UNSET_NULL_STRING || k == Kind.UNSET_EMPTY;
            else apply = k == Kind.MANUAL && d.refreshOf().equals(rawString(tag));
            if (!apply) continue;
            String cur = rawString(tag);
            if (k != null && d.value().equals(cur)) continue;
            m.put(tag, new JsonPrimitive(d.value()));
            changed = true;
        }
        return changed ? new TagConfig(m, new ArrayList<>(warnings)) : this;
    }

    /** A decision for one tag: the value to store ("null" or an item id); refreshOf = the manual id being replaced. */
    public record Decision(String value, String refreshOf) {
        public static Decision fill(String value) { return new Decision(value, null); }
    }

    public byte[] serialize() {
        JsonObject o = new JsonObject();
        entries.forEach(o::add);
        return GSON.toJson(o).getBytes(StandardCharsets.UTF_8);
    }

    /** Semantic equality (same keys, same order, same values). */
    public boolean sameAs(TagConfig other) {
        return other != null && new ArrayList<>(entries.entrySet()).equals(new ArrayList<>(other.entries.entrySet()));
    }
}
