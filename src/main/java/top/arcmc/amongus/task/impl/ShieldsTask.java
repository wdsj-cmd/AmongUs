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
import top.arcmc.amongus.task.TaskVisuals;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 护盾系统（短任务）：点亮全部护盾节点。
 *
 * 点击一个节点会翻转它自己和左右相邻节点（环形）；初始状态由随机操作打乱，必定可解。
 */
public final class ShieldsTask implements Task {

    private static final int[] SLOTS = {10, 11, 12, 13, 14};
    private static final int NODES = 5;
    private static final int SCRAMBLE_CLICKS = 6;

    private final Messages messages;

    public ShieldsTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "shields";
    }

    @Override
    public Component displayName() {
        return Component.text("护盾系统");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private final boolean[] lit = new boolean[NODES];

        private Gui() {
            super(ShieldsTask.this.messages);
            java.util.Arrays.fill(lit, true);
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < SCRAMBLE_CLICKS; i++) {
                applyToggle(random.nextInt(NODES));
            }
            if (allLit()) {
                applyToggle(random.nextInt(NODES));
            }
        }

        @Override
        protected int size() {
            return 27;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.shields.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            for (int i = 0; i < SLOTS.length; i++) {
                boolean on = lit[i];
                putButton(inventory, SLOTS[i], ItemBuilder.of(on ? Material.SEA_LANTERN : Material.GRAY_CONCRETE)
                        .name(messages.component(on ? "task.shields.lit" : "task.shields.unlit",
                                "node", String.valueOf(i + 1)))
                        .lore(List.of(messages.component("task.shields.toggle")))
                        .hideAll()
                        .glow(on)
                        .build());
            }
        }

        @Override
        public String debugInfo() {
            return "lit=" + java.util.Arrays.toString(lit);
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            int index = indexOf(slot);
            if (index < 0) {
                return;
            }
            applyToggle(index);
            if (allLit()) {
                // 护盾完成时播放一次性完成特效；做任务过程中不再持续发光。
                if (context.room().activeSettings().taskVisual()) {
                    var state = context.room().participant(player.getUniqueId());
                    TaskVisuals.completion(player, !TaskVisuals.canBroadcast(context.task(), state));
                }
                context.advance();
                return;
            }
            refresh(player, context);
        }

        private void applyToggle(int index) {
            lit[index] = !lit[index];
            lit[(index + NODES - 1) % NODES] = !lit[(index + NODES - 1) % NODES];
            lit[(index + 1) % NODES] = !lit[(index + 1) % NODES];
        }

        private boolean allLit() {
            for (boolean value : lit) {
                if (!value) {
                    return false;
                }
            }
            return true;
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
