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

import java.util.concurrent.ThreadLocalRandom;

public final class CourseTask implements Task {
    private static final int ROWS = 3;
    private static final int COLUMNS = 7;

    private final Messages messages;

    public CourseTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "course";
    }

    @Override
    public Component displayName() {
        return messages.component("task.course.title");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {
        private final boolean mirror = ThreadLocalRandom.current().nextBoolean();
        private int row = 1;
        private int column;

        private Gui() {
            super(CourseTask.this.messages);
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
            inventory.setItem(4, tile(Material.MAP, "info"));
            for (int y = 0; y < ROWS; y++) {
                for (int x = 0; x < COLUMNS; x++) {
                    int slot = (y + 1) * 9 + x + 1;
                    if (y == row && x == column) {
                        inventory.setItem(slot, tile(Material.COMPASS, "current"));
                    } else if (y == 1 && x == COLUMNS - 1) {
                        putButton(inventory, slot, tile(Material.LODESTONE, "destination"));
                    } else if (obstructed(y, x)) {
                        inventory.setItem(slot, tile(Material.RED_STAINED_GLASS_PANE, "blocked"));
                    } else {
                        if (adjacent(y, x)) {
                            putButton(inventory, slot, tile(Material.LIGHT_BLUE_STAINED_GLASS_PANE, "reachable"));
                        } else {
                            inventory.setItem(slot, tile(Material.GRAY_STAINED_GLASS_PANE, "space"));
                        }
                    }
                }
            }
        }

        private ItemStack tile(Material material, String label) {
            return ItemBuilder.of(material).name(messages.component("task.course." + label)).hideAll().build();
        }

        private boolean obstructed(int row, int column) {
            return (column == 2 && row != (mirror ? 2 : 0)) || (column == 4 && row != (mirror ? 0 : 2));
        }

        private boolean adjacent(int y, int x) {
            return Math.abs(y - row) + Math.abs(x - column) == 1;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            int y = slot / 9 - 1;
            int x = slot % 9 - 1;
            if (context.task().completed() || y < 0 || y >= ROWS || x < 0 || x >= COLUMNS) {
                return;
            }
            if (!adjacent(y, x) || obstructed(y, x)) {
                context.actionBar("task.course.invalid-step");
                return;
            }
            row = y;
            column = x;
            if (row == 1 && column == COLUMNS - 1) {
                context.advance();
            } else {
                refresh(player, context);
            }
        }
    }
}
