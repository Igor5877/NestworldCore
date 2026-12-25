package net.nestworld.inspector.sdk.commands;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Parser id → {@link ArgumentKind}, and the vanilla 1.20.1 numeric parser ids (fallback when the Forge registry snapshot
 * is not available). Anything else is UNKNOWN (text input).
 */
public final class ArgumentCatalog {
    private ArgumentCatalog() {}

    /** Vanilla 1.20.1 order of {@code minecraft:command_argument_type} (ArgumentTypeInfos bootstrap order). */
    public static final List<String> VANILLA_1_20_1 = List.of(
            "brigadier:bool", "brigadier:float", "brigadier:double", "brigadier:integer", "brigadier:long", "brigadier:string",
            "minecraft:entity", "minecraft:game_profile", "minecraft:block_pos", "minecraft:column_pos", "minecraft:vec3",
            "minecraft:vec2", "minecraft:block_state", "minecraft:block_predicate", "minecraft:item_stack",
            "minecraft:item_predicate", "minecraft:color", "minecraft:component", "minecraft:message",
            "minecraft:nbt_compound_tag", "minecraft:nbt_tag", "minecraft:nbt_path", "minecraft:objective",
            "minecraft:objective_criteria", "minecraft:operation", "minecraft:particle", "minecraft:angle", "minecraft:rotation",
            "minecraft:scoreboard_slot", "minecraft:score_holder", "minecraft:swizzle", "minecraft:team", "minecraft:item_slot",
            "minecraft:resource_location", "minecraft:function", "minecraft:entity_anchor", "minecraft:int_range",
            "minecraft:float_range", "minecraft:dimension", "minecraft:gamemode", "minecraft:time", "minecraft:resource_or_tag",
            "minecraft:resource_or_tag_key", "minecraft:resource", "minecraft:resource_key", "minecraft:template_mirror",
            "minecraft:template_rotation", "minecraft:heightmap", "minecraft:uuid");

    private static final Map<String, ArgumentKind> KINDS = new HashMap<>();

    static {
        put(ArgumentKind.BOOLEAN, "brigadier:bool");
        put(ArgumentKind.FLOAT, "brigadier:float");
        put(ArgumentKind.DOUBLE, "brigadier:double");
        put(ArgumentKind.INTEGER, "brigadier:integer");
        put(ArgumentKind.LONG, "brigadier:long");
        put(ArgumentKind.ENTITY, "minecraft:entity");
        put(ArgumentKind.GAME_PROFILE, "minecraft:game_profile");
        put(ArgumentKind.BLOCK_POS, "minecraft:block_pos");
        put(ArgumentKind.COLUMN_POS, "minecraft:column_pos");
        put(ArgumentKind.VEC3, "minecraft:vec3");
        put(ArgumentKind.VEC2, "minecraft:vec2");
        put(ArgumentKind.BLOCK_STATE, "minecraft:block_state");
        put(ArgumentKind.BLOCK_PREDICATE, "minecraft:block_predicate");
        put(ArgumentKind.ITEM, "minecraft:item_stack");
        put(ArgumentKind.ITEM_PREDICATE, "minecraft:item_predicate");
        put(ArgumentKind.COLOR, "minecraft:color");
        put(ArgumentKind.TEXT_COMPONENT, "minecraft:component");
        put(ArgumentKind.MESSAGE, "minecraft:message");
        put(ArgumentKind.NBT_COMPOUND, "minecraft:nbt_compound_tag");
        put(ArgumentKind.NBT_TAG, "minecraft:nbt_tag");
        put(ArgumentKind.NBT_PATH, "minecraft:nbt_path");
        put(ArgumentKind.OBJECTIVE, "minecraft:objective");
        put(ArgumentKind.OBJECTIVE_CRITERIA, "minecraft:objective_criteria");
        put(ArgumentKind.OPERATION, "minecraft:operation");
        put(ArgumentKind.PARTICLE, "minecraft:particle");
        put(ArgumentKind.ANGLE, "minecraft:angle");
        put(ArgumentKind.ROTATION, "minecraft:rotation");
        put(ArgumentKind.SCOREBOARD_SLOT, "minecraft:scoreboard_slot");
        put(ArgumentKind.SCORE_HOLDER, "minecraft:score_holder");
        put(ArgumentKind.SWIZZLE, "minecraft:swizzle");
        put(ArgumentKind.TEAM, "minecraft:team");
        put(ArgumentKind.ITEM_SLOT, "minecraft:item_slot");
        put(ArgumentKind.RESOURCE_LOCATION, "minecraft:resource_location");
        put(ArgumentKind.FUNCTION, "minecraft:function");
        put(ArgumentKind.ENTITY_ANCHOR, "minecraft:entity_anchor");
        put(ArgumentKind.INT_RANGE, "minecraft:int_range");
        put(ArgumentKind.FLOAT_RANGE, "minecraft:float_range");
        put(ArgumentKind.DIMENSION, "minecraft:dimension");
        put(ArgumentKind.GAMEMODE, "minecraft:gamemode");
        put(ArgumentKind.TIME, "minecraft:time");
        put(ArgumentKind.RESOURCE, "minecraft:resource_or_tag", "minecraft:resource_or_tag_key", "minecraft:resource",
                "minecraft:resource_key");
        put(ArgumentKind.TEMPLATE_MIRROR, "minecraft:template_mirror");
        put(ArgumentKind.TEMPLATE_ROTATION, "minecraft:template_rotation");
        put(ArgumentKind.HEIGHTMAP, "minecraft:heightmap");
        put(ArgumentKind.UUID, "minecraft:uuid");
        put(ArgumentKind.ENUM, "forge:enum");
        put(ArgumentKind.MOD_ID, "forge:modid");
    }

    private static void put(ArgumentKind k, String... ids) {
        for (String id : ids) KINDS.put(id, k);
    }

    /** Kind of a parser, refined by its properties (string mode, players-only entity). */
    public static ArgumentKind kindOf(String parser, Map<String, String> props) {
        if ("brigadier:string".equals(parser)) {
            String m = props.getOrDefault("mode", "");
            return switch (m) {
                case "word" -> ArgumentKind.WORD;
                case "greedy" -> ArgumentKind.GREEDY_STRING;
                default -> ArgumentKind.QUOTABLE_STRING;
            };
        }
        ArgumentKind k = KINDS.getOrDefault(parser, ArgumentKind.UNKNOWN);
        if (k == ArgumentKind.ENTITY && "true".equals(props.get("playersOnly"))) return ArgumentKind.PLAYER;
        return k;
    }

    /** True when the parser id is one this SDK can decode from the raw packet (known property layout). */
    public static boolean knownLayout(String parser) {
        return "brigadier:string".equals(parser) || KINDS.containsKey(parser);
    }
}
