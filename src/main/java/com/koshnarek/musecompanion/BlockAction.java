package com.koshnarek.musecompanion;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Finite block operation. Reach is checked throughout; no automatic approach in v1. */
final class BlockAction implements Action<CompanionContext> {
    private final String operation;
    private final BlockPos pos;
    private final int slot;
    private final ItemStack expectedItem;
    private BlockState initial;
    private float progress;
    private boolean cracking;

    BlockAction(String operation, BlockPos pos, int slot, ItemStack item) {
        this.operation = operation;
        this.pos = pos.immutable();
        this.slot = slot;
        this.expectedItem = item.copy();
    }

    public String type() { return operation; }
    public String mode() { return switch (operation) {
        case "mine" -> "mining";
        case "place" -> "placing";
        default -> "interacting";
    }; }
    public boolean finite() { return true; }
    public String describe() { return "target=" + pos.getX() + "," + pos.getY() + "," + pos.getZ(); }

    public void start(CompanionContext ctx) {
        initial = ctx.self().serverLevel().getBlockState(pos);
    }

    public ActionResult tick(CompanionContext ctx) {
        var p = ctx.self();
        if (p == null) return ActionResult.failed("despawned");
        var level = p.serverLevel();
        if (!BlockAccess.reachable(p, pos)) return ActionResult.failed("out_of_reach");
        if (!level.mayInteract(p, pos)) return ActionResult.failed("denied");
        BlockState state = level.getBlockState(pos);
        if (!state.equals(initial)) return ActionResult.failed("block_changed");
        if (operation.equals("mine")) {
            if (state.isAir() || state.getDestroySpeed(level, pos) < 0
                    || ctx.config().blockedMiningTypes.contains(BlockAccess.id(state))) return ActionResult.failed("protected");
            if (BlockAccess.hit(p, pos) == null) return ActionResult.failed("not_visible");
            Navigator.lookAt(p, Vec3.atCenterOf(pos));
            float rate = state.getDestroyProgress(p, level, pos);
            if (rate <= 0) return ActionResult.failed("unbreakable");
            progress += rate;
            p.swing(InteractionHand.MAIN_HAND);
            level.destroyBlockProgress(p.getId(), pos, Math.min(9, (int)(progress * 10)));
            cracking = true;
            if (progress < 1) return ActionResult.running();
            boolean broken = p.gameMode.destroyBlock(pos);
            clear(p);
            if (!broken) return ActionResult.failed("denied");
            ctx.inventoryChanged();
            return done();
        }
        if (operation.equals("place")) {
            var inv = p.getInventory();
            ItemStack stack = inv.getItem(slot);
            if (!(stack.getItem() instanceof BlockItem) || !ItemStack.isSameItemSameComponents(stack, expectedItem)) {
                return ActionResult.failed("item_changed");
            }
            var hit = BlockAccess.placement(p, pos, stack);
            if (hit == null) return ActionResult.failed("no_placement");
            if (!level.mayInteract(p, hit.getBlockPos())
                    || !p.mayUseItemAt(hit.getBlockPos(), hit.getDirection(), stack)) {
                return ActionResult.failed("denied");
            }
            Navigator.lookAt(p, hit.getLocation());
            int selected = inv.selected;
            ItemStack held = inv.getItem(selected);
            if (slot != selected) {
                inv.setItem(selected, stack);
                inv.setItem(slot, held);
            }
            boolean sneaking = p.isShiftKeyDown();
            InteractionResult result;
            try {
                p.setShiftKeyDown(true);
                result = p.gameMode.useItemOn(p, level, p.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
            } finally {
                p.setShiftKeyDown(sneaking);
                if (slot != selected) {
                    ItemStack remainder = inv.getItem(selected);
                    inv.setItem(selected, held);
                    inv.setItem(slot, remainder);
                }
                ctx.inventoryChanged();
            }
            if (!result.consumesAction() || level.getBlockState(pos).equals(initial)) {
                return ActionResult.failed("cannot_place");
            }
            p.swing(InteractionHand.MAIN_HAND);
            return done();
        }
        var hit = BlockAccess.hit(p, pos);
        if (hit == null) return ActionResult.failed("not_visible");
        Navigator.lookAt(p, hit.getLocation());
        int selected = p.getInventory().selected;
        ItemStack held = p.getInventory().getItem(selected);
        InteractionResult result;
        try {
            p.getInventory().setItem(selected, ItemStack.EMPTY);
            result = p.gameMode.useItemOn(p, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
        } finally {
            p.getInventory().setItem(selected, held);
        }
        if (!result.consumesAction()) return ActionResult.failed("cannot_interact");
        p.swing(InteractionHand.MAIN_HAND);
        return done();
    }

    private ActionResult done() {
        return ActionResult.done(Map.of("x", pos.getX(), "y", pos.getY(), "z", pos.getZ()));
    }

    private void clear(net.neoforged.neoforge.common.util.FakePlayer p) {
        if (cracking) p.serverLevel().destroyBlockProgress(p.getId(), pos, -1);
        cracking = false;
    }

    public void cancel(CompanionContext ctx) {
        if (ctx.self() != null) clear(ctx.self());
        ctx.navigator().reset();
    }
}
