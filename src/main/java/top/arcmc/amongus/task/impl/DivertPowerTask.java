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

import java.util.List;

/**
 * 配电（长任务，两步）。
 *
 * 第一步在 A 点打开两个开关；第二步到 B 点点击接通电源。
 * 如果地图把它配成单步任务（没有 next-point），打开两个开关即完成。
 */
public final class DivertPowerTask implements Task {

    private static final int SWITCH_A = 11;
    private static final int SWITCH_B = 15;
    private static final int CONNECT_SLOT = 13;

    private final Messages messages;

    public DivertPowerTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "divert";
    }

    @Override
    public Component displayName() {
        return Component.text("配电控制");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private boolean switchA;
        private boolean switchB;

        private Gui() {
            super(DivertPowerTask.this.messages);
        }

        @Override
        protected int size() {
            return 27;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.divert.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            if (context.task().step() <= 1) {
                putButton(inventory, SWITCH_A, switchItem(switchA));
                putButton(inventory, SWITCH_B, switchItem(switchB));
                inventory.setItem(4, ItemBuilder.of(Material.REDSTONE_TORCH)
                        .name(messages.component("task.divert.step1"))
                        .hideAll()
                        .build());
                return;
            }
            putButton(inventory, CONNECT_SLOT, ItemBuilder.of(Material.REDSTONE_BLOCK)
                    .name(messages.component("task.divert.connect"))
                    .lore(List.of(messages.component("task.divert.step2")))
                    .hideAll()
                    .glow(true)
                    .build());
            inventory.setItem(4, ItemBuilder.of(Material.REDSTONE_TORCH)
                    .name(messages.component("task.divert.step2"))
                    .hideAll()
                    .build());
        }

        private org.bukkit.inventory.ItemStack switchItem(boolean on) {
            return ItemBuilder.of(Material.LEVER)
                    .name(messages.component(on ? "task.divert.switch-on" : "task.divert.switch-off"))
                    .hideAll()
                    .glow(on)
                    .build();
        }

        @Override
        public String debugInfo() {
            return "a=" + switchA + " b=" + switchB;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (context.task().step() <= 1) {
                if (slot == SWITCH_A) {
                    switchA = !switchA;
                } else if (slot == SWITCH_B) {
                    switchB = !switchB;
                } else {
                    return;
                }
                if (switchA && switchB) {
                    context.advance();
                    context.close();
                    return;
                }
                refresh(player, context);
                return;
            }
            if (slot == CONNECT_SLOT) {
                context.advance();
            }
        }
    }
}
