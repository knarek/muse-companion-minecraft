package com.koshnarek.musecompanion;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Bounded A* pathfinding over block positions, server side.
 *
 * A node is a "feet" position: solid ground below, two blocks of
 * headroom, no hazards. Neighbours are the 8 horizontal directions;
 * for each, the feet height may step up 1 block or drop up to 3.
 * Water is passable at extra cost (the companion swims slowly);
 * lava, fire, cactus and magma are avoided. Closed doors, fences
 * and walls block movement (the companion does not open doors).
 *
 * The search is capped (expansions and radius) so it can never stall
 * a server tick; on failure the caller falls back gracefully.
 */
public final class Pathfinder {
    private static final int MAX_EXPANSIONS = 3000;
    private static final double MAX_RADIUS = 36.0;
    private static final int MAX_DROP = 3;

    private Pathfinder() {
    }

    private record Node(BlockPos pos, double g, double f, Node parent) {
    }

    /**
     * Finds a path from start to near goal (within ~2 blocks).
     * Returns waypoint centres (feet positions), or null if none.
     */
    public static List<Vec3> findPath(ServerLevel level, Vec3 start, Vec3 goal) {
        BlockPos startPos = groundAt(level, BlockPos.containing(start));
        BlockPos goalPos = BlockPos.containing(goal);
        if (startPos == null) {
            return null;
        }
        Map<BlockPos, Double> bestG = new HashMap<>();
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        open.add(new Node(startPos, 0, heuristic(startPos, goalPos), null));
        bestG.put(startPos, 0.0);
        int expansions = 0;
        while (!open.isEmpty() && expansions < MAX_EXPANSIONS) {
            Node cur = open.poll();
            if (cur.g > bestG.getOrDefault(cur.pos, Double.MAX_VALUE) + 1e-9) {
                continue;
            }
            expansions++;
            if (isGoal(cur.pos, goalPos)) {
                return reconstruct(cur);
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    boolean diagonal = dx != 0 && dz != 0;
                    if (diagonal && (!passableColumn(level, cur.pos.offset(dx, 0, 0))
                            || !passableColumn(level, cur.pos.offset(0, 0, dz)))) {
                        continue; // do not cut corners through walls
                    }
                    BlockPos next = stepTo(level, cur.pos, dx, dz);
                    if (next == null) {
                        continue;
                    }
                    double horiz = Math.hypot(next.getX() - startPos.getX(),
                            next.getZ() - startPos.getZ());
                    if (horiz > MAX_RADIUS) {
                        continue;
                    }
                    double cost = diagonal ? 1.414 : 1.0;
                    int dy = next.getY() - cur.pos.getY();
                    if (dy > 0) {
                        cost += 0.6; // step up / jump
                    } else if (dy < 0) {
                        cost += 0.25 * -dy; // drop
                    }
                    if (inWater(level, next)) {
                        cost += 3.0;
                    }
                    double g = cur.g + cost;
                    if (g < bestG.getOrDefault(next, Double.MAX_VALUE) - 1e-9) {
                        bestG.put(next, g);
                        open.add(new Node(next, g, g + heuristic(next, goalPos), cur));
                    }
                }
            }
        }
        return null;
    }

    private static boolean isGoal(BlockPos pos, BlockPos goal) {
        double dx = pos.getX() - goal.getX();
        double dz = pos.getZ() - goal.getZ();
        return dx * dx + dz * dz <= 4.0 && Math.abs(pos.getY() - goal.getY()) <= 2;
    }

    private static double heuristic(BlockPos pos, BlockPos goal) {
        double dx = pos.getX() - goal.getX();
        double dz = pos.getZ() - goal.getZ();
        double dy = pos.getY() - goal.getY();
        return Math.sqrt(dx * dx + dz * dz) + Math.abs(dy) * 0.5;
    }

    private static List<Vec3> reconstruct(Node node) {
        List<BlockPos> blocks = new ArrayList<>();
        for (Node n = node; n != null; n = n.parent) {
            blocks.add(n.pos);
        }
        java.util.Collections.reverse(blocks);
        // Smooth: drop collinear intermediate points on flat stretches.
        List<Vec3> waypoints = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            if (i > 0 && i < blocks.size() - 1) {
                BlockPos a = blocks.get(i - 1), b = blocks.get(i), c = blocks.get(i + 1);
                if (a.getY() == b.getY() && b.getY() == c.getY()
                        && Integer.signum(b.getX() - a.getX()) == Integer.signum(c.getX() - b.getX())
                        && Integer.signum(b.getZ() - a.getZ()) == Integer.signum(c.getZ() - b.getZ())) {
                    continue;
                }
            }
            BlockPos p = blocks.get(i);
            waypoints.add(new Vec3(p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
        }
        return waypoints;
    }

    /** Feet position reachable by moving (dx,dz) from cur, or null. */
    private static BlockPos stepTo(ServerLevel level, BlockPos cur, int dx, int dz) {
        for (int dy = 1; dy >= -MAX_DROP; dy--) {
            BlockPos candidate = cur.offset(dx, dy, dz);
            if (isWalkable(level, candidate)) {
                // Stepping up needs headroom above the current position too.
                if (dy > 0 && !passable(level, cur.above(2))) {
                    return null;
                }
                return candidate;
            }
        }
        return null;
    }

    /** Nearest walkable feet position at or below pos (searches down 3, up 1). */
    private static BlockPos groundAt(ServerLevel level, BlockPos pos) {
        for (int dy = 1; dy >= -3; dy--) {
            BlockPos candidate = pos.offset(0, dy, 0);
            if (isWalkable(level, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isWalkable(ServerLevel level, BlockPos feet) {
        if (!passable(level, feet) || !passable(level, feet.above())) {
            return false;
        }
        if (hazard(level, feet) || hazard(level, feet.below())) {
            return false;
        }
        if (inWater(level, feet)) {
            return true; // swim: no ground needed
        }
        BlockState below = level.getBlockState(feet.below());
        if (below.is(BlockTags.FENCES) || below.is(BlockTags.WALLS)) {
            return false;
        }
        return !below.getCollisionShape(level, feet.below()).isEmpty();
    }

    private static boolean passableColumn(ServerLevel level, BlockPos feet) {
        return passable(level, feet) && passable(level, feet.above());
    }

    private static boolean passable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.is(Blocks.LAVA) || state.getFluidState().is(FluidTags.LAVA)) {
            return false;
        }
        return state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean hazard(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.CACTUS) || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
                || state.getFluidState().is(FluidTags.LAVA);
    }

    private static boolean inWater(ServerLevel level, BlockPos feet) {
        return level.getFluidState(feet).is(FluidTags.WATER);
    }
}
