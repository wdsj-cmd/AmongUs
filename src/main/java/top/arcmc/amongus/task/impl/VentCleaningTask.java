package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

public final class VentCleaningTask implements Task {

    private static final List<Integer> VENT_SLOTS = List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25);
    private static final List<Material> DEBRIS = List.of(
            Material.PAPER, Material.STICK, Material.COBWEB, Material.FLINT, Material.IRON_NUGGET);

    private final Messages messages;

    public VentCleaningTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "clean_vent";
    }

    @Override
    public Component displayName() {
        return messages.component("task.clean-vent.title");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {
        private final Map<Integer, Material> remaining = new HashMap<>();

        private Gui() {
            super(VentCleaningTask.this.messages);
            List<Integer> slots = new ArrayList<>(VENT_SLOTS);
            Collections.shuffle(slots, ThreadLocalRandom.current());
            for (int index = 0; index < DEBRIS.size(); index++) {
                remaining.put(slots.get(index), DEBRIS.get(index));
            }
        }

        @Override
        protected int size() {
            return 36;
        }

        @Override
        protected Component title(TaskContext context) {
            return displayName();
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            inventory.setItem(4, ItemBuilder.of(Material.BOOK)
                    .name(messages.component("task.clean-vent.instructions")).hideAll().build());
            var emptySlot = ItemBuilder.of(Material.GRAY_STAINED_GLASS_PANE)
                    .name(Component.empty()).hideAll().build();
            for (int slot : VENT_SLOTS) {
                inventory.setItem(slot, emptySlot);
            }
            remaining.forEach((slot, material) -> putButton(inventory, slot, ItemBuilder.of(material)
                    .name(messages.component("task.clean-vent.debris")).hideAll().build()));
            inventory.setItem(31, ItemBuilder.of(Material.BRUSH)
                    .name(messages.component("task.clean-vent.progress",
                            "cleared", DEBRIS.size() - remaining.size(), "total", DEBRIS.size()))
                    .hideAll().build());
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (context.task().completed() || remaining.remove(slot) == null) {
                return;
            }
            if (remaining.isEmpty()) {
                context.advance();
            } else {
                refresh(player, context);
            }
        }
    }
}
