package com.koshnarek.musecompanion;

import java.util.*;
import java.util.function.Function;

/** Tick-independent edge tracker. Stores identities only, never game entities. */
public final class PerceptionTracker {
    public record Seen(UUID id, String category, double distance) {}
    public record Edge(Seen seen, boolean near, String reason) {}
    private final Map<UUID, Seen> tracked = new HashMap<>();
    private final double radius;
    private final int limit;
    private final Set<String> categories;
    private static final Comparator<Seen> ORDER = Comparator.comparingDouble(Seen::distance)
            .thenComparing(Seen::id);

    public PerceptionTracker(double radius, int limit, Set<String> categories) {
        if (radius < 0 || limit < 1) throw new IllegalArgumentException();
        this.radius = radius;
        this.limit = limit;
        this.categories = Set.copyOf(categories);
    }

    public void clear() { tracked.clear(); }
    public List<Seen> current() { return tracked.values().stream().sorted(ORDER).toList(); }

    /** Observations include the hysteresis band. Resolver explains missing entities. */
    public List<Edge> update(Collection<Seen> observations, Function<UUID, String> fate) {
        Map<UUID, Seen> observed = new HashMap<>();
        for (Seen s : observations) observed.put(s.id(), s);
        List<Edge> edges = new ArrayList<>();
        for (Seen old : current()) {
            Seen now = observed.get(old.id());
            String reason = null;
            if (now == null) {
                reason = fate.apply(old.id());
                if (reason == null) reason = "removed";
            } else if (!old.category().equals(now.category()) || !categories.contains(now.category())) {
                reason = "removed";
            } else if (now.distance() > radius + 4) {
                reason = "out_of_range";
            }
            if (reason != null) {
                tracked.remove(old.id());
                edges.add(new Edge(old, false, reason));
            } else {
                tracked.put(old.id(), now);
            }
        }
        for (Seen candidate : observed.values().stream().sorted(ORDER).toList()) {
            if (tracked.containsKey(candidate.id()) || !categories.contains(candidate.category())
                    || candidate.distance() > radius) continue;
            if (tracked.size() >= limit) {
                Seen worst = tracked.values().stream().max(ORDER).orElseThrow();
                if (worst.distance() - candidate.distance() < 2) continue;
                tracked.remove(worst.id());
                edges.add(new Edge(worst, false, "evicted"));
            }
            tracked.put(candidate.id(), candidate);
            edges.add(new Edge(candidate, true, null));
        }
        return edges;
    }
}
