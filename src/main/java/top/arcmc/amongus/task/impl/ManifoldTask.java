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
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 解锁舱门（短任务）：把 1~10 按顺序点完，点错从头开始。
 */
public final class ManifoldTask implements Task {

    private static final int[] SLOTS = {10, 11, 12, 13, 14, 19, 20, 21, 22, 23};
    private static final int TOTAL = 10;

    private final Messages messages;

    public ManifoldTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "manifold";
    }

    @Override
    public Component displayName() {
        return Component.text("解锁舱门");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private final List<Integer> order = new ArrayList<>();
        private int next = 1;

        private Gui() {
            super(ManifoldTask.this.messages);
            for (int i = 1; i <= TOTAL; i++) {
                order.add(i);
            }
            Collections.shuffle(order, ThreadLocalRandom.current());
        }

        @Override
        protected int size() {
            return 36;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.manifold.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            for (int i = 0; i < SLOTS.length; i++) {
                int number = order.get(i);
                if (number < next) {
                    putButton(inventory, SLOTS[i], ItemBuilder.of(Material.LIME_STAINED_GLASS_PANE)
                            .name(messages.component("task.manifold.done"))
                            .hideAll()
                            .build());
                } else {
                    putButton(inventory, SLOTS[i], ItemBuilder.of(Material.PAPER)
                            .name(Text.parse("<yellow>" + number))
                            .hideAll()
                            .build());
                }
            }
        }

        @Override
        public String debugInfo() {
            return "order=" + order + " next=" + next;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            int index = indexOf(slot);
            if (index < 0) {
                return;
            }
            int number = order.get(index);
            if (number == next) {
                next++;
                refresh(player, context);
                if (next > TOTAL) {
                    context.advance();
                }
                return;
            }
            next = 1;
            context.actionBar("task.manifold.wrong");
            refresh(player, context);
        }

        private int indexOf(int slot) {
            for (int i = 0; i < SLOTS.length; i++) {
                if (SLOTS[i] == slot) {
                    return i;
                }
            }
            return -1;
        }
    }
}
