package com.koshnarek.musecompanion;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The mod's version, read from /musecompanion-version.txt, which the build
 * generates from src/main/templates (the file holds ${mod_version}, expanded
 * by generateModMetadata). "unknown" when the resource is missing, so a
 * misconfigured build never breaks the mod. Plain Java.
 */
final class ModVersion {
    private static final String VALUE = load();

    private ModVersion() {
    }

    static String get() {
        return VALUE;
    }

    private static String load() {
        try (InputStream in = ModVersion.class.getResourceAsStream("/musecompanion-version.txt")) {
            if (in == null) {
                return "unknown";
            }
            String v = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            return v.isEmpty() ? "unknown" : v;
        } catch (IOException e) {
            return "unknown";
        }
    }
}
