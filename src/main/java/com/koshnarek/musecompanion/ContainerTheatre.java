package com.koshnarek.musecompanion;

import java.util.ArrayList;
import java.util.List;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;

/** Short-lived vanilla container animations, independent of item transfer results. */
final class ContainerTheatre {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    record Ticket(ServerLevel level, BlockPos pos, BaseContainerBlockEntity box, Player player) {}
    private record Pending(Ticket ticket, int ticks) {}
    private final List<Pending> pending = new ArrayList<>();

    List<Ticket> open(ServerLevel level, BlockPos pos, Player player) {
        var opened = new ArrayList<Ticket>();
        try {
            var state = level.getBlockState(pos);
            openOne(level, pos, player, opened);
            if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)
                    && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                openOne(level, pos.relative(ChestBlock.getConnectedDirection(state)), player, opened);
            }
        } catch (RuntimeException e) {
            LOG.debug("Container animation could not start", e);
        }
        return opened;
    }

    private void openOne(ServerLevel level, BlockPos pos, Player player, List<Ticket> opened) {
        if (!level.hasChunkAt(pos)) return;
        var entity = level.getBlockEntity(pos);
        if (!(entity instanceof ChestBlockEntity) && !(entity instanceof BarrelBlockEntity)) return;
        var box = (BaseContainerBlockEntity) entity;
        // Existing viewers already provide the animation. Avoid changing their opener count.
        if (box instanceof ChestBlockEntity && ChestBlockEntity.getOpenCount(level, pos) > 0) return;
        if (box instanceof BarrelBlockEntity && level.getBlockState(pos).getValue(BarrelBlock.OPEN)) return;
        for (Pending p : pending) if (p.ticket().box() == box) return;
        box.startOpen(player);
        opened.add(new Ticket(level, pos.immutable(), box, player));
    }

    void finish(List<Ticket> opened, int ticks) {
        for (Ticket ticket : opened) {
            if (ticks == 0) close(ticket);
            else pending.add(new Pending(ticket, ticks));
        }
    }

    void tick() {
        var iter = pending.listIterator();
        while (iter.hasNext()) {
            Pending p = iter.next();
            if (p.ticks() <= 1) {
                close(p.ticket());
                iter.remove();
            } else {
                iter.set(new Pending(p.ticket(), p.ticks() - 1));
            }
        }
    }

    void closeAll() {
        for (Pending p : pending) close(p.ticket());
        pending.clear();
    }

    private void close(Ticket t) {
        try {
            var level = t.level();
            if (!level.hasChunkAt(t.pos()) || level.getBlockEntity(t.pos()) != t.box()) return;
            // Vanilla periodically recounts real menus. If a real viewer arrived,
            // let that recount reconcile the count instead of decrementing their opener.
            for (var viewer : level.players()) {
                if (viewer == t.player() || !(viewer.containerMenu instanceof ChestMenu menu)) continue;
                var container = menu.getContainer();
                if (container == t.box() || container instanceof CompoundContainer both && both.contains(t.box())) return;
            }
            if (t.box() instanceof ChestBlockEntity && ChestBlockEntity.getOpenCount(level, t.pos()) <= 0) return;
            if (t.box() instanceof BarrelBlockEntity
                    && !level.getBlockState(t.pos()).getValue(BarrelBlock.OPEN)) return;
            t.box().stopOpen(t.player());
        } catch (RuntimeException e) {
            LOG.debug("Container animation could not close", e);
        }
    }
}
