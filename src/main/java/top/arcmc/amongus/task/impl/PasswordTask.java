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

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 输入密码（短任务）。
 */
public final class PasswordTask implements Task {

    private static final Map<Integer, Integer> KEYS = Map.ofEntries(
            Map.entry(10, 1), Map.entry(11, 2), Map.entry(12, 3),
            Map.entry(19, 4), Map.entry(20, 5), Map.entry(21, 6),
            Map.entry(28, 7), Map.entry(29, 8), Map.entry(30, 9),
            Map.entry(22, 0)
    );

    private final Messages messages;

    public PasswordTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "password";
    }

    @Override
    public Component displayName() {
        return Component.text("输入密码");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private final String code = String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
        private String input = "";

        private Gui() {
            super(PasswordTask.this.messages);
        }

        @Override
        protected int size() {
            return 36;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.password.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            inventory.setItem(4, ItemBuilder.of(Material.PAPER)
                    .name(Text.parse("<gold>密码任务"))
                    .lore(List.of(messages.component("task.password.code", "code", code)))
                    .hideAll()
                    .build());
            String shown = input + "_".repeat(Math.max(0, 4 - input.length()));
            inventory.setItem(13, ItemBuilder.of(Material.BOOK)
                    .name(messages.component("task.password.input", "input", shown))
                    .hideAll()
                    .build());
            for (Map.Entry<Integer, Integer> entry : KEYS.entrySet()) {
                putButton(inventory, entry.getKey(), ItemBuilder.of(Material.PAPER)
                        .name(Text.parse("<yellow>" + entry.getValue()))
                        .lore(List.of(messages.component("task.password.digit", "digit", String.valueOf(entry.getValue()))))
                        .hideAll()
                        .build());
            }
            putButton(inventory, 15, ItemBuilder.of(Material.BARRIER)
                    .name(messages.component("task.password.clear"))
                    .hideAll()
                    .build());
            putButton(inventory, 16, ItemBuilder.of(Material.LIME_CONCRETE)
                    .name(messages.component("task.password.submit"))
                    .hideAll()
                    .build());
        }

        @Override
        public String debugInfo() {
            return "code=" + code + " input=" + input;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (slot < 0 || slot >= size()) {
                return;
            }
            Integer digit = KEYS.get(slot);
            if (digit != null) {
                if (input.length() < 4) {
                    input += digit;
                }
                refresh(player, context);
                return;
            }
            if (slot == 15) {
                input = "";
                refresh(player, context);
                return;
            }
            if (slot == 16) {
                if (code.equals(input)) {
                    context.advance();
                } else {
                    input = "";
                    context.actionBar("task.password.wrong");
                    refresh(player, context);
                }
            }
        }
    }
}
