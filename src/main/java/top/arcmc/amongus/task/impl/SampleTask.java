package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.gui.TaskGuiSession;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

import java.util.List;
import java.util.UUID;

/**
 * 检验样本（短任务）：点击开始后读条，倒计时由 TaskManager 持有并在侧边栏显示。
 *
 * 读条期间可以关闭 GUI 离开，计时不会中断；回来后重新右键任务点继续。
 * 读条完成后返回任务点选择异常样本；选错需要重新计时。
 */
public final class SampleTask implements Task {

    private static final int[] SLOTS = {10, 11, 12, 13, 14};
    private static final int START_SLOT = 22;
    private static final int DEFAULT_SECONDS = 5;

    private final Messages messages;

    public SampleTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "sample";
    }

    @Override
    public Component displayName() {
        return Component.text("检验样本");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui(player, context).open(player, context);
    }

    private final class Gui extends TaskGui {

        private final int anomaly;
        private TaskHandle displayTimer;

        private Gui(Player player, TaskContext context) {
            super(SampleTask.this.messages);
            this.anomaly = anomalyFor(player.getUniqueId(), context.task().startPoint().id());
        }

        @Override
        protected int size() {
            return 27;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.sample.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            long remaining = context.manager().taskTimerRemaining(context.player(), context.task());
            boolean ready = remaining == 0L;
            for (int i = 0; i < SLOTS.length; i++) {
                boolean abnormal = ready && i == anomaly;
                var sample = ItemBuilder.of(abnormal ? Material.LIME_DYE : Material.LIGHT_GRAY_DYE)
                        .name(messages.component("task.sample.sample", "index", String.valueOf(i + 1)))
                        .hideAll()
                        .glow(abnormal)
                        .build();
                if (ready) {
                    putButton(inventory, SLOTS[i], sample);
                } else {
                    inventory.setItem(SLOTS[i], sample);
                }
            }
            inventory.setItem(4, ItemBuilder.of(Material.BOOK)
                    .name(messages.component("task.sample.info"))
                    .hideAll()
                    .build());

            Component startName;
            boolean scanning = remaining > 0L;
            if (scanning) {
                startName = messages.component("task.sample.scanning",
                        "seconds", String.valueOf(remaining));
            } else if (ready) {
                startName = messages.component("task.sample.ready");
            } else {
                startName = messages.component("task.sample.start");
            }
            var start = ItemBuilder.of(Material.CLOCK)
                    .name(startName)
                    .lore(List.of(messages.component("task.sample.info")))
                    .hideAll()
                    .glow(ready)
                    .build();
            if (remaining < 0) {
                putButton(inventory, START_SLOT, start);
            } else {
                inventory.setItem(START_SLOT, start);
            }
            if (scanning) {
                ensureDisplayTimer(context);
            }
        }

        /**
         * GUI 打开期间每秒刷新显示；关闭 GUI 只会停止显示刷新，不影响 TaskManager 里的真实计时。
         */
        private void ensureDisplayTimer(TaskContext context) {
            if (displayTimer != null) {
                return;
            }
            Player player = context.player();
            displayTimer = context.scheduler().runAtEntityTimer(player, () -> {
                if (!player.isOnline() || !isOpen(player)) {
                    cancelDisplayTimer();
                    return;
                }
                if (context.manager().taskTimerRemaining(player, context.task()) <= 0L) {
                    cancelDisplayTimer();
                }
                refresh(player, context);
            }, 20L, 20L);
        }

        private boolean isOpen(Player player) {
            return player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder
                    && holder.payload() instanceof TaskGuiSession session
                    && session.gui() == this;
        }

        private void cancelDisplayTimer() {
            if (displayTimer != null) {
                displayTimer.cancel();
                displayTimer = null;
            }
        }

        @Override
        public void onClose(Player player, TaskContext context) {
            cancelDisplayTimer();
        }

        @Override
        public String debugInfo() {
            return "anomaly=" + anomaly;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            long remaining = context.manager().taskTimerRemaining(player, context.task());
            if (slot == START_SLOT) {
                if (remaining < 0L) {
                    context.manager().startTaskTimer(player, context.task(), sampleSeconds(context));
                    ensureDisplayTimer(context);
                    refresh(player, context);
                }
                return;
            }
            if (remaining != 0L) {
                return;
            }
            int index = indexOf(slot);
            if (index < 0) {
                return;
            }
            if (index == anomaly) {
                cancelDisplayTimer();
                context.advance();
                return;
            }
            context.manager().clearTaskTimer(player.getUniqueId(), context.task());
            context.actionBar("task.sample.wrong");
            refresh(player, context);
        }

        /**
         * 检验读条秒数：任务点 wait-seconds > 地图 tasks.sample-seconds > 默认 5 秒。
         */
        private int sampleSeconds(TaskContext context) {
            int pointSeconds = context.task().currentPoint().config().waitSeconds();
            if (pointSeconds > 0) {
                return pointSeconds;
            }
            int mapSeconds = context.room().map().sampleSeconds();
            return mapSeconds > 0 ? mapSeconds : DEFAULT_SECONDS;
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

    /**
     * 同一玩家、同一任务点的异常样本固定，关闭/重开 GUI 不会改变。
     */
    private static int anomalyFor(UUID playerId, String taskId) {
        int hash = 31 * (playerId == null ? 0 : playerId.hashCode())
                + (taskId == null ? 0 : taskId.hashCode());
        return Math.floorMod(hash, SLOTS.length);
    }
}
