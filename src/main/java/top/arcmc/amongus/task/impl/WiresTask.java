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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 连接电线（短任务）：左列选颜色，右列点同色配对。
 */
public final class WiresTask implements Task {

    private static final int[] LEFT_SLOTS = {10, 12, 14, 16};
    private static final int[] RIGHT_SLOTS = {19, 21, 23, 25};
    private static final Material[] WOOLS = {
            Material.RED_WOOL, Material.BLUE_WOOL, Material.GREEN_WOOL, Material.YELLOW_WOOL
    };
    private static final String[] COLOR_NAMES = {"红", "蓝", "绿", "黄"};

    private final Messages messages;

    public WiresTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "wires";
    }

    @Override
    public Component displayName() {
        return Component.text("连接电线");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private final List<Integer> rightColors = new ArrayList<>(List.of(0, 1, 2, 3));
        private final Set<Integer> matched = new HashSet<>();
        private Integer selectedLeft = null;

        private Gui() {
            super(WiresTask.this.messages);
            Collections.shuffle(rightColors, ThreadLocalRandom.current());
        }

        @Override
        protected int size() {
            return 27;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.wires.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            for (int i = 0; i < LEFT_SLOTS.length; i++) {
                if (matched.contains(i)) {
                    inventory.setItem(LEFT_SLOTS[i], ItemBuilder.of(Material.LIME_STAINED_GLASS_PANE)
                            .name(messages.component("task.wires.matched"))
                            .hideAll()
                            .build());
                } else {
                    putButton(inventory, LEFT_SLOTS[i], ItemBuilder.of(WOOLS[i])
                            .name(messages.component("task.wires.left", "color", COLOR_NAMES[i]))
                            .hideAll()
                            .glow(selectedLeft != null && selectedLeft == i)
                            .build());
                }
            }
            for (int i = 0; i < RIGHT_SLOTS.length; i++) {
                int color = rightColors.get(i);
                if (matched.contains(color)) {
                    inventory.setItem(RIGHT_SLOTS[i], ItemBuilder.of(Material.LIME_STAINED_GLASS_PANE)
                            .name(messages.component("task.wires.matched"))
                            .hideAll()
                            .build());
                } else {
                    putButton(inventory, RIGHT_SLOTS[i], ItemBuilder.of(WOOLS[color])
                            .name(messages.component("task.wires.right", "color", COLOR_NAMES[color]))
                            .hideAll()
                            .build());
                }
            }
        }

        @Override
        public String debugInfo() {
            return "right=" + rightColors + " matched=" + matched + " selected=" + selectedLeft;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (slot < 0 || slot >= size()) {
                return;
            }
            int leftIndex = indexOf(LEFT_SLOTS, slot);
            if (leftIndex >= 0) {
                if (!matched.contains(leftIndex)) {
                    selectedLeft = leftIndex;
                    refresh(player, context);
                }
                return;
            }
            int rightIndex = indexOf(RIGHT_SLOTS, slot);
            if (rightIndex < 0) {
                return;
            }
            if (selectedLeft == null) {
                return;
            }
            int color = rightColors.get(rightIndex);
            if (color == selectedLeft) {
                matched.add(selectedLeft);
                selectedLeft = null;
                refresh(player, context);
                if (matched.size() >= LEFT_SLOTS.length) {
                    context.advance();
                }
            } else {
                selectedLeft = null;
                context.actionBar("task.wires.mismatch");
                refresh(player, context);
            }
        }

        private int indexOf(int[] slots, int slot) {
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] == slot) {
                    return i;
                }
            }
            return -1;
        }
    }
}
