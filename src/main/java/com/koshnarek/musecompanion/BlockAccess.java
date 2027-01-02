package com.koshnarek.musecompanion;

import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

/** Shared block queries and interaction geometry. All calls run on the server thread. */
final class BlockAccess {
    static final double REACH = 4.5;
    private BlockAccess() {}

    static boolean loaded(FakePlayer p, BlockPos pos) {
        var level = p.serverLevel();
        return level.isInWorldBounds(pos) && level.hasChunkAt(pos);
    }

    static boolean reachable(FakePlayer p, BlockPos pos) {
        return loaded(p, pos) && p.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) <= REACH * REACH;
    }

    static BlockHitResult ray(FakePlayer p, Vec3 end) {
        return p.serverLevel().clip(new ClipContext(p.getEyePosition(), end,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p));
    }

    static BlockHitResult hit(FakePlayer p, BlockPos pos) {
        var level = p.serverLevel();
        var shape = level.getBlockState(pos).getShape(level, pos);
        Vec3 point = shape.isEmpty() ? Vec3.atCenterOf(pos)
                : shape.bounds().getCenter().add(pos.getX(), pos.getY(), pos.getZ());
        BlockHitResult hit = ray(p, point);
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos) ? hit : null;
    }

    /** Find a visible supporting face whose placement context resolves to the requested block. */
    static BlockHitResult placement(FakePlayer p, BlockPos pos, ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem)) return null;
        var level = p.serverLevel();
        var faces = new ArrayList<Direction>(java.util.List.of(Direction.values()));
        faces.sort(Comparator.comparingDouble(d ->
                Vec3.atCenterOf(pos.relative(d)).distanceToSqr(p.getEyePosition())));
        for (Direction d : faces) {
            BlockPos support = pos.relative(d);
            if (!loaded(p, support) || level.getBlockState(support).canBeReplaced()) continue;
            Direction face = d.getOpposite();
            Vec3 point = Vec3.atCenterOf(support).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.499));
            BlockHitResult hit = ray(p, point);
            if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(support)
                    || hit.getDirection() != face) continue;
            var context = new net.minecraft.world.item.context.BlockPlaceContext(
                    p, net.minecraft.world.InteractionHand.MAIN_HAND, stack, hit);
            if (context.getClickedPos().equals(pos) && context.canPlace()) return hit;
        }
        return null;
    }

    static String id(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static <T extends Comparable<T>> String value(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    static String describe(FakePlayer p, BlockPos pos) {
        if (!loaded(p, pos)) return "error: block is not loaded";
        BlockState state = p.serverLevel().getBlockState(pos);
        var props = new JsonObj();
        for (Property<?> property : state.getProperties()) props.put(property.getName(), value(state, property));
        return new JsonObj().put("x", pos.getX()).put("y", pos.getY()).put("z", pos.getZ())
                .put("block", id(state)).putRaw("properties", props.build()).build();
    }

    static String look(FakePlayer p) {
        Vec3 eye = p.getEyePosition(), end = eye.add(p.getLookAngle().scale(16));
        BlockHitResult block = ray(p, end);
        double max = block.getType() == HitResult.Type.MISS ? 16 * 16 : eye.distanceToSqr(block.getLocation());
        var entity = ProjectileUtil.getEntityHitResult(p, eye, end,
                p.getBoundingBox().expandTowards(p.getLookAngle().scale(16)).inflate(1),
                e -> e.isAlive() && !e.isSpectator() && e.isPickable(), max);
        if (entity != null) {
            Entity e = entity.getEntity();
            return new JsonObj().put("type", "entity").put("uuid", e.getUUID().toString())
                    .put("entity", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString())
                    .put("distance", eye.distanceTo(entity.getLocation())).build();
        }
        if (block.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = block.getBlockPos();
            return new JsonObj().put("type", "block").put("block", id(p.serverLevel().getBlockState(pos)))
                    .put("x", pos.getX()).put("y", pos.getY()).put("z", pos.getZ())
                    .put("distance", eye.distanceTo(block.getLocation())).build();
        }
        return new JsonObj().put("type", "miss").build();
    }

    /** Only ordinary chests and barrels, honoring locks and chest obstruction. */
    static Container container(FakePlayer p, BlockPos pos) {
        if (!reachable(p, pos) || !p.serverLevel().mayInteract(p, pos) || hit(p, pos) == null) return null;
        var level = p.serverLevel();
        var be = level.getBlockEntity(pos);
        if (be instanceof BarrelBlockEntity barrel && barrel.canOpen(p) && barrel.stillValid(p)) return barrel;
        if (be instanceof ChestBlockEntity chest && chest.canOpen(p) && chest.stillValid(p)
                && level.getBlockState(pos).getBlock() instanceof ChestBlock block) {
            var state = level.getBlockState(pos);
            if (state.hasProperty(ChestBlock.TYPE)
                    && state.getValue(ChestBlock.TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
                if (!loaded(p, other) || !(level.getBlockEntity(other) instanceof ChestBlockEntity second)
                        || !second.canOpen(p)) return null;
            }
            return ChestBlock.getContainer(block, state, level, pos, false);
        }
        return null;
    }

    static String containerJson(Container container) {
        var items = new ArrayList<String>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty()) items.add(new JsonObj().put("slot", i)
                    .put("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())
                    .put("count", stack.getCount()).build());
        }
        return new JsonObj().putRaw("items", "[" + String.join(",", items) + "]").build();
    }
}
