package net.nestworld.inspector.sdk.commands;

/**
 * Normalised argument kinds for building forms (INS-021). {@link #UNKNOWN} → plain text input with the game's own
 * suggestions (never guessed).
 */
public enum ArgumentKind {
    BOOLEAN, INTEGER, LONG, FLOAT, DOUBLE,
    /** brigadier:string single word. */
    WORD,
    /** brigadier:string quotable phrase ("…" allowed). */
    QUOTABLE_STRING,
    /** brigadier:string greedy: the rest of the line. */
    GREEDY_STRING,
    /** minecraft:message — rest of line with selectors. */
    MESSAGE,
    ENTITY, PLAYER, GAME_PROFILE, SCORE_HOLDER,
    BLOCK_POS, COLUMN_POS, VEC3, VEC2, ROTATION, ANGLE,
    DIMENSION, BLOCK_STATE, BLOCK_PREDICATE, ITEM, ITEM_PREDICATE, RESOURCE_LOCATION, RESOURCE, FUNCTION,
    TIME, COLOR, TEXT_COMPONENT, NBT_COMPOUND, NBT_TAG, NBT_PATH, UUID, GAMEMODE, ENUM, MOD_ID,
    INT_RANGE, FLOAT_RANGE, OBJECTIVE, OBJECTIVE_CRITERIA, TEAM, OPERATION, PARTICLE, SWIZZLE, ITEM_SLOT, SCOREBOARD_SLOT,
    ENTITY_ANCHOR, TEMPLATE_MIRROR, TEMPLATE_ROTATION, HEIGHTMAP,
    UNKNOWN;

    /** Suggested GUI field type (a hint; the GUI decides). */
    public String fieldHint() {
        return switch (this) {
            case BOOLEAN -> "toggle";
            case INTEGER, LONG, FLOAT, DOUBLE -> "number";
            case WORD, QUOTABLE_STRING, MESSAGE, GREEDY_STRING, UNKNOWN, TEXT_COMPONENT, NBT_COMPOUND, NBT_TAG, NBT_PATH -> "text";
            case ENTITY, PLAYER, GAME_PROFILE, SCORE_HOLDER -> "entity";
            case BLOCK_POS, COLUMN_POS, VEC3, VEC2, ROTATION, ANGLE -> "coordinates";
            case DIMENSION, BLOCK_STATE, BLOCK_PREDICATE, ITEM, ITEM_PREDICATE, RESOURCE_LOCATION, RESOURCE, FUNCTION, MOD_ID -> "resource";
            case TIME -> "duration";
            case COLOR, GAMEMODE, ENUM, TEMPLATE_MIRROR, TEMPLATE_ROTATION, HEIGHTMAP, ENTITY_ANCHOR, OPERATION, SWIZZLE,
                    ITEM_SLOT, SCOREBOARD_SLOT -> "choice";
            case UUID -> "uuid";
            case INT_RANGE, FLOAT_RANGE -> "range";
            case OBJECTIVE, OBJECTIVE_CRITERIA, TEAM, PARTICLE -> "resource";
        };
    }
}
