package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.gui.TaskGuiSession;
import top.arcmc.amongus.map.ExplosionPoint;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;
import top.arcmc.amongus.task.TaskVisuals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 击落陨石：箱子 GUI 中随机摆放石头，每 3 秒换一次位置；
 * 点击石头会在任务点配置的 explosion 坐标轮流播放爆炸特效。
 */
public final class AsteroidTask implements Task {

    private static final int SIZE = 27;
    private static final int INFO_SLOT = 26;
    private static final int ASTEROID_COUNT = 6;
    private static final int REQUIRED_HITS = 10;
    private static final long REFRESH_TICKS = 60L;

    private final Messages messages;

    public AsteroidTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "asteroid";
    }

    @Override
    public Component displayName() {
        return Component.text("击落陨石");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private final Set<Integer> asteroidSlots = new HashSet<>();
        private int hits;
        private int explosionIndex;
        private TaskHandle refreshTimer;

        private Gui() {
            super(AsteroidTask.this.messages);
            randomize();
        }

        @Override
        protected int size() {
            return SIZE;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.asteroid.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            for (int slot : asteroidSlots) {
                putButton(inventory, slot, ItemBuilder.of(Material.STONE)
                        .name(messages.component("task.asteroid.rock"))
                        .hideAll()
                        .build());
            }
            inventory.setItem(INFO_SLOT, ItemBuilder.of(Material.PAPER)
                    .name(messages.component("task.asteroid.progress",
                            "hits", String.valueOf(hits),
                            "target", String.valueOf(REQUIRED_HITS)))
                    .hideAll()
                    .build());
            ensureTimer(context);
        }

        private void randomize() {
            asteroidSlots.clear();
            List<Integer> slots = new ArrayList<>();
            for (int i = 0; i < SIZE; i++) {
                if (i != INFO_SLOT) {
                    slots.add(i);
                }
            }
            Collections.shuffle(slots, ThreadLocalRandom.current());
            for (int i = 0; i < Math.min(ASTEROID_COUNT, slots.size()); i++) {
                asteroidSlots.add(slots.get(i));
            }
        }

        private void ensureTimer(TaskContext context) {
            if (refreshTimer != null) {
                return;
            }
            Player player = context.player();
            refreshTimer = context.scheduler().runAtEntityTimer(player, () -> {
                if (!player.isOnline() || !isOpen(player)) {
                    cancelTimer();
                    return;
                }
                randomize();
                refresh(player, context);
            }, REFRESH_TICKS, REFRESH_TICKS);
        }

        private boolean isOpen(Player player) {
            return player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder
                    && holder.payload() instanceof TaskGuiSession session
                    && session.gui() == this;
        }

        private void cancelTimer() {
            if (refreshTimer != null) {
                refreshTimer.cancel();
                refreshTimer = null;
            }
        }

        @Override
        public void onClose(Player player, TaskContext context) {
            cancelTimer();
        }

        @Override
        public String debugInfo() {
            return "hits=" + hits + " slots=" + asteroidSlots;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (!asteroidSlots.remove(slot)) {
                return;
            }
            hits++;
            playExplosion(context);
            if (hits >= REQUIRED_HITS) {
                cancelTimer();
                context.advance();
                return;
            }
            refresh(player, context);
        }

        private void playExplosion(TaskContext context) {
            // 陨石爆炸属于“任务可视化”，关闭后不再发包/播放音效。
            if (!context.room().activeSettings().taskVisual() || context.task().fake()) {
                return;
            }
            Location point = context.task().currentPoint().location();
            World world = point.getWorld();
            if (world == null) {
                return;
            }
            List<ExplosionPoint> configured = context.task().currentPoint().config().explosionPoints();
            Location effect;
            if (configured.isEmpty()) {
                effect = point.clone();
            } else {
                int index = Math.floorMod(explosionIndex++, configured.size());
                effect = configured.get(index).toLocation(world);
            }
            Player player = context.player();
            var state = context.room().participant(player.getUniqueId());
            if (TaskVisuals.canBroadcast(context.task(), state)) {
                world.spawnParticle(Particle.EXPLOSION_EMITTER, effect, 1,
                        0.0D, 0.0D, 0.0D, 0.0D);
                world.playSound(effect, Sound.ENTITY_GENERIC_EXPLODE, 1.0F, 1.0F);
            } else {
                player.spawnParticle(Particle.EXPLOSION_EMITTER, effect, 1,
                        0.0D, 0.0D, 0.0D, 0.0D);
                player.playSound(effect, Sound.ENTITY_GENERIC_EXPLODE, 1.0F, 1.0F);
            }
        }
    }
}
