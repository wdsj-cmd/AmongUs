package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;
import top.arcmc.amongus.task.TaskVisuals;

public final class RefuelTask implements Task {
    private static final int PUMP = 20;
    private static final int BLEED = 24;
    private static final int CONFIRM = 31;
    private static final int MIN_PRESSURE = 60;
    private static final int MAX_PRESSURE = 70;

    private final Messages messages;

    public RefuelTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "refuel";
    }

    @Override
    public Component displayName() {
        return messages.component("task.refuel.title");
    }

    @Override
    public void open(Player player, TaskContext context) {
        var task = context.task();
        // 长链中途回到起始补给站时重新装罐。
        boolean refilling = task.step() == 1 || (task.step() < task.totalSteps()
                && task.currentPoint().location().equals(task.startPoint().location()));
        new Gui(!refilling).open(player, context);
    }

    private final class Gui extends TaskGui {
        private final boolean delivery;
        private int level;

        private Gui(boolean delivery) {
            super(RefuelTask.this.messages);
            this.delivery = delivery;
            level = delivery ? 100 : 0;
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
                    .name(messages.component(delivery ? "task.refuel.delivery-info" : "task.refuel.pressure-info",
                            "min", MIN_PRESSURE, "max", MAX_PRESSURE, "level", level)).hideAll().build());
            for (int i = 1; i <= 7; i++) {
                boolean filled = level >= Math.ceil(100.0D * i / 7);
                Material marker = filled ? Material.CYAN_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE;
                inventory.setItem(9 + i, item(marker, "level"));
            }
            putButton(inventory, PUMP, item(Material.LEVER, delivery ? "transfer" : "pump"));
            if (!delivery) {
                putButton(inventory, BLEED, item(Material.TRIPWIRE_HOOK, "bleed"));
            }
            putButton(inventory, CONFIRM, item(ready() ? Material.LIME_DYE : Material.GRAY_DYE, delivery ? "connect" : "seal"));
        }

        private ItemStack item(Material material, String label) {
            return ItemBuilder.of(material).name(messages.component("task.refuel." + label, "level", level))
                    .hideAll().build();
        }

        private boolean ready() {
            return delivery ? level == 0 : level >= MIN_PRESSURE && level <= MAX_PRESSURE;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (context.task().completed()) {
                return;
            }
            if (slot == CONFIRM) {
                if (!ready()) {
                    context.actionBar(delivery ? "task.refuel.transfer-first" : "task.refuel.pressure-invalid",
                            "min", MIN_PRESSURE, "max", MAX_PRESSURE);
                    return;
                }
                if (delivery) {
                    TaskVisuals.engineIgnition(context);
                }
                context.advance();
                return;
            }
            if (slot == PUMP) {
                level = delivery ? Math.max(0, level - 25) : Math.min(100, level + 25);
            } else if (slot == BLEED && !delivery) {
                level = Math.max(0, level - 10);
            } else {
                return;
            }
            refresh(player, context);
        }
    }
}
