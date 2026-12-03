package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.task.AssignedTask;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;

public final class HeadingTask implements Task {
    private static final int HEADING_LEFT = 10;
    private static final int HEADING_RIGHT = 16;
    private static final int PITCH_DOWN = 19;
    private static final int PITCH_UP = 25;
    private static final int CONFIRM = 31;
    private static final int ANGLE_STEP = 15;
    private static final int RECENT_PLAYER_LIMIT = 4096;

    private record Angles(int heading, int pitch) {}

    private final Messages messages;
    private final Map<AssignedTask, Angles> taskTargets = new WeakHashMap<>();
    private final LinkedHashMap<UUID, Angles> recentTargets = new LinkedHashMap<>(16, 0.75F, true);

    public HeadingTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "heading";
    }

    @Override
    public Component displayName() {
        return messages.component("task.heading.title");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui(targetFor(context.task(), player.getUniqueId())).open(player, context);
    }

    private synchronized Angles targetFor(AssignedTask task, UUID playerId) {
        return taskTargets.computeIfAbsent(task, ignored -> {
            var previous = recentTargets.get(playerId);
            var random = ThreadLocalRandom.current();
            Angles next;
            do {
                next = new Angles(random.nextBoolean() ? -2 : 2, random.nextBoolean() ? -1 : 1);
            } while (next.equals(previous));
            recentTargets.put(playerId, next);
            if (recentTargets.size() > RECENT_PLAYER_LIMIT) {
                recentTargets.pollFirstEntry();
            }
            return next;
        });
    }

    private final class Gui extends TaskGui {
        private final Angles target;
        private int heading;
        private int pitch;

        private Gui(Angles target) {
            super(HeadingTask.this.messages);
            this.target = target;
        }

        @Override
        protected int size() {
            return 45;
        }

        @Override
        protected Component title(TaskContext context) {
            return displayName();
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            inventory.setItem(4, ItemBuilder.of(Material.BOOK)
                    .name(messages.component("task.heading.info")).hideAll().build());
            arrow(inventory, HEADING_LEFT, "heading-left");
            arrow(inventory, HEADING_RIGHT, "heading-right");
            arrow(inventory, PITCH_DOWN, "pitch-down");
            arrow(inventory, PITCH_UP, "pitch-up");
            dial(inventory, 13, "heading", heading, target.heading());
            dial(inventory, 22, "pitch", pitch, target.pitch());
            putButton(inventory, CONFIRM, ItemBuilder.of(aligned() ? Material.LIME_DYE : Material.GRAY_DYE)
                    .name(messages.component("task.heading.confirm")).build());
        }

        private void arrow(Inventory inventory, int slot, String label) {
            putButton(inventory, slot, ItemBuilder.of(Material.ARROW).name(messages.component("task.heading." + label))
                    .hideAll().build());
        }

        private void dial(Inventory inventory, int slot, String label, int current, int target) {
            inventory.setItem(slot, ItemBuilder.of(current == target ? Material.LIME_STAINED_GLASS : Material.COPPER_INGOT)
                    .name(messages.component("task.heading." + label))
                    .lore(List.of(messages.component("task.heading.reading", "current", current * ANGLE_STEP,
                            "target", target * ANGLE_STEP))).hideAll().build());
        }

        private boolean aligned() {
            return heading == target.heading() && pitch == target.pitch();
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (context.task().completed()) {
                return;
            }
            switch (slot) {
                case HEADING_LEFT -> heading = Math.max(-2, heading - 1);
                case HEADING_RIGHT -> heading = Math.min(2, heading + 1);
                case PITCH_DOWN -> pitch = Math.max(-2, pitch - 1);
                case PITCH_UP -> pitch = Math.min(2, pitch + 1);
                case CONFIRM -> {
                    if (aligned()) {
                        context.advance();
                    } else {
                        context.actionBar("task.heading.not-aligned");
                    }
                    return;
                }
                default -> { return; }
            }
            refresh(player, context);
        }
    }
}
