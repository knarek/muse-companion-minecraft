package com.koshnarek.musecompanion;

import java.util.List;
import java.util.Locale;

/**
 * Formats of /status, kept apart from the game code so they can be tested.
 * Plain Java.
 *
 * Text status (what clients already parse) keeps its original prefix
 * ("spawned dim=... pos=... follow=...") and only ever grows at the end:
 *
 *   spawned dim=minecraft:overworld pos=1.0,64.0,2.0 follow=Steve
 *       mode=following action=- owner=Steve version=0.5.1
 */
final class StatusFormat {
    private StatusFormat() {
    }

    /** The key=value pairs appended after the original text status. */
    static String suffix(String mode, long actionId, String owner, String version, String describe) {
        StringBuilder sb = new StringBuilder();
        sb.append(" mode=").append(mode)
                .append(" action=").append(actionId == 0 ? "-" : Long.toString(actionId))
                .append(" owner=").append(owner == null || owner.isEmpty() ? "-" : owner)
                .append(" version=").append(version);
        if (describe != null && !describe.isEmpty()) {
            sb.append(' ').append(describe);
        }
        return sb.toString();
    }

    /**
     * GET /status?format=json. dim/pos/follow are only present while spawned
     * (pass dim=null, pos=null when despawned).
     */
    static String json(String mode, long actionId, String owner, String version,
                       List<String> features, String dim, double[] pos, String follow) {
        return json(mode, actionId, owner, version, features, dim, pos, follow, null);
    }

    static String json(String mode, long actionId, String owner, String version,
                       List<String> features, String dim, double[] pos, String follow, double[] target) {
        boolean spawned = dim != null;
        JsonObj o = new JsonObj().put("spawned", spawned).put("mode", mode);
        if (actionId == 0) {
            o.put("action", (String) null);
        } else {
            o.put("action", actionId);
        }
        o.put("owner", owner == null || owner.isEmpty() ? null : owner)
                .put("version", version)
                .putRaw("features", JsonObj.array(features));
        if (spawned) {
            o.put("dim", dim)
                    .putRaw("pos", String.format(Locale.ROOT, "[%.1f,%.1f,%.1f]", pos[0], pos[1], pos[2]))
                    .put("follow", follow);
        }
        if (target != null) {
            o.putRaw("target", new JsonObj().put("x", target[0]).put("y", target[1])
                    .put("z", target[2]).build());
        }
        return o.build();
    }
}
