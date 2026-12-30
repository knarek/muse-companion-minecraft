package com.koshnarek.musecompanion;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Parsing of config values, kept apart from CompanionConfig so it can be tested. Plain Java. */
final class ConfigValues {
    private static final Pattern TYPE_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private ConfigValues() {
    }

    /** "true"/"false" (any case); anything else gives the default. */
    static boolean bool(String raw, boolean def) {
        if (raw == null) {
            return def;
        }
        String s = raw.strip();
        if (s.equalsIgnoreCase("true")) {
            return true;
        }
        if (s.equalsIgnoreCase("false")) {
            return false;
        }
        return def;
    }

    /** An integer within [min, max]; anything else gives the default. */
    static int intInRange(String raw, int min, int max, int def) {
        try {
            int v = Integer.parseInt(raw.strip());
            return v >= min && v <= max ? v : def;
        } catch (RuntimeException e) {
            return def;
        }
    }

    /**
     * Comma-separated namespaced ids ("minecraft:villager, minecraft:cat").
     * Entries without a namespace get "minecraft:"; invalid entries are
     * dropped. A blank value is an empty set (an explicit "protect nothing").
     */
    static Set<String> idSet(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) {
            return out;
        }
        for (String part : raw.split(",")) {
            String id = part.strip().toLowerCase(Locale.ROOT);
            if (id.isEmpty()) {
                continue;
            }
            if (id.indexOf(':') < 0) {
                id = "minecraft:" + id;
            }
            if (TYPE_ID.matcher(id).matches()) {
                out.add(id);
            }
        }
        return out;
    }
}
