package com.koshnarek.musecompanion;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What the agent asked to attack, parsed from the "target" argument. Plain Java.
 *
 *   nearest-hostile        the closest hostile mob within the target radius
 *   minecraft:zombie       the closest entity of that type within the radius
 *   Steve                  a player by name; if nobody online has that name,
 *                          the closest entity of type minecraft:steve (so
 *                          "zombie" works as a shortcut for "minecraft:zombie")
 */
public record TargetSpec(Kind kind, String value) {

    public enum Kind { NEAREST_HOSTILE, TYPE, PLAYER_OR_TYPE }

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern TYPE_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    /** @throws IllegalArgumentException with a message that is safe to show to the agent */
    public static TargetSpec parse(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException(
                    "target is required (a player name, an entity type like minecraft:zombie, or nearest-hostile)");
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.equals("nearest-hostile") || lower.equals("nearest_hostile")) {
            return new TargetSpec(Kind.NEAREST_HOSTILE, "nearest-hostile");
        }
        if (s.indexOf(':') >= 0) {
            if (!TYPE_ID.matcher(lower).matches()) {
                throw new IllegalArgumentException("invalid entity type '" + s + "'");
            }
            return new TargetSpec(Kind.TYPE, lower);
        }
        if (NAME.matcher(s).matches()) {
            return new TargetSpec(Kind.PLAYER_OR_TYPE, s);
        }
        throw new IllegalArgumentException("invalid target '" + s + "'");
    }

    /** The entity type id to search for, or null for nearest-hostile. */
    public String typeId() {
        return switch (kind) {
            case NEAREST_HOSTILE -> null;
            case TYPE -> value;
            case PLAYER_OR_TYPE -> "minecraft:" + value.toLowerCase(Locale.ROOT);
        };
    }
}
