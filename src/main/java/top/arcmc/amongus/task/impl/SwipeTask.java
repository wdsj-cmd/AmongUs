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

import java.util.concurrent.ThreadLocalRandom;

/**
 * 刷身份证（短任务）：指针在绿色区域时点击确认。
 *
 * GUI 内有 9 格滑动条，指针来回移动；指针进入中间绿色格时点击确认即完成。
 */
public final class SwipeTask implements Task {

    private static final int TRACK_START = 9;
    private static final int TRACK_LENGTH = 9;
    // 可命中区域 2 格（0~8 轨道中间偏右）。
    private static final int GREEN_FROM = 4;
    private static final int GREEN_TO = 5;
    private static final int CONFIRM_SLOT = 22;

    private final Messages messages;

    public SwipeTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "swipe";
    }

    @Override
    public Component displayName() {
        return Component.text("刷卡验证");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui().open(player, context);
    }

    private final class Gui extends TaskGui {

        private int pointer;
        private int direction = 1;
        // 每步间隔 tick 数；每次碰到两端回弹后重新随机。
        private int speedTicks;
        private TaskHandle timer;

        private Gui() {
            super(SwipeTask.this.messages);
        }

        @Override
        protected int size() {
            return 27;
        }

        @Override
        protected Component title(TaskContext context) {
            return messages.component("task.swipe.title");
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            for (int i = 0; i < TRACK_LENGTH; i++) {
                Material material = i >= GREEN_FROM && i <= GREEN_TO
                        ? Material.LIME_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE;
                inventory.setItem(TRACK_START + i, ItemBuilder.of(material)
                        .name(Component.empty()).hideAll().build());
            }
            inventory.setItem(TRACK_START + pointer, ItemBuilder.of(Material.NAME_TAG)
                    .name(messages.component("task.swipe.pointer")).hideAll().build());
            inventory.setItem(4, ItemBuilder.of(Material.MAP)
                    .name(messages.component("task.swipe.info")).hideAll().build());
            putButton(inventory, CONFIRM_SLOT, ItemBuilder.of(Material.LIME_CONCRETE)
                    .name(messages.component("task.swipe.confirm")).hideAll().build());
            ensureTimer(context);
        }

        private void ensureTimer(TaskContext context) {
            if (timer != null) {
                return;
            }
            if (speedTicks <= 0) {
                speedTicks = randomSpeed();
            }
            scheduleNext(context);
        }

        /**
         * 每一步用随机间隔重新调度；回弹时换一个新的速度。
         */
        private void scheduleNext(TaskContext context) {
            Player player = context.player();
            timer = context.scheduler().runAtEntityLater(player,
                    () -> tick(player, context), Math.max(1, speedTicks));
        }

        private void tick(Player player, TaskContext context) {
            timer = null;
            if (!player.isOnline() || !isOpen(player)) {
                return;
            }
            pointer += direction;
            if (pointer >= TRACK_LENGTH - 1) {
                pointer = TRACK_LENGTH - 1;
                direction = -1;
                speedTicks = randomSpeed();
            } else if (pointer <= 0) {
                pointer = 0;
                direction = 1;
                speedTicks = randomSpeed();
            }
            // 先排下一次移动，再刷新 GUI，避免 populate 里的 ensureTimer 重复启动。
            scheduleNext(context);
            refresh(player, context);
        }

        private static int randomSpeed() {
            // 2~6 tick 一步（约 100~300ms），随机速度增加刷卡难度。
            return ThreadLocalRandom.current().nextInt(2, 7);
        }

        private boolean isOpen(Player player) {
            return player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder
                    && holder.payload() instanceof TaskGuiSession session
                    && session.gui() == this;
        }

        private void cancelTimer() {
            if (timer != null) {
                timer.cancel();
                timer = null;
            }
        }

        @Override
        public void onClose(Player player, TaskContext context) {
            cancelTimer();
        }

        @Override
        public String debugInfo() {
            return "pointer=" + pointer + " direction=" + direction + " speedTicks=" + speedTicks;
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (slot != CONFIRM_SLOT) {
                return;
            }
            if (pointer >= GREEN_FROM && pointer <= GREEN_TO) {
                cancelTimer();
                context.advance();
                return;
            }
            context.actionBar("task.swipe.fail");
            pointer = 0;
            direction = 1;
            speedTicks = randomSpeed();
            refresh(player, context);
        }
    }
}
