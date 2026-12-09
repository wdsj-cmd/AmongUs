package top.arcmc.amongus.gui;

import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.task.TaskContext;

/**
 * 任务小游戏 GUI 基类。
 *
 * 所有 open/关闭/点击都在玩家实体调度器上执行。
 */
public abstract class TaskGui {

    protected final Messages messages;

    protected TaskGui(Messages messages) {
        this.messages = messages;
    }

    public final void open(Player player, TaskContext context) {
        context.scheduler().runAtEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            TaskGuiSession session = new TaskGuiSession(this, context);
            GuiHolder holder = new GuiHolder(GuiType.TASK, session);
            Inventory inventory = holder.createInventory(size(), title(context));
            populate(inventory, context);
            if (player.openInventory(inventory) != null) {
                if (!onOpened(player, context)) {
                    player.closeInventory();
                    return;
                }
                var task = context.task();
                Sound sound = context.plugin().pluginConfig().taskMenuOpenSound(task == null ? null : task.task().id());
                if (sound.volume() > 0) {
                    player.playSound(sound, Sound.Emitter.self());
                }
            }
        });
    }

    protected abstract int size();

    protected abstract Component title(TaskContext context);

    protected abstract void populate(Inventory inventory, TaskContext context);

    public abstract void handleClick(Player player, int slot, TaskContext context);

    /** Start work only after the inventory opening has been accepted. */
    protected boolean onOpened(Player player, TaskContext context) {
        return true;
    }

    public void onClose(Player player, TaskContext context) {
    }

    /**
     * 调试用：输出小游戏内部状态。
     */
    public String debugInfo() {
        return "";
    }

    public final int guiSize() {
        return size();
    }

    /**
     * 在同一 GUI 内刷新物品（点击后不重新打开）。
     */
    protected final void refresh(Player player, TaskContext context) {
        Inventory inventory = player.getOpenInventory().getTopInventory();
        if (inventory.getHolder() instanceof GuiHolder holder
                && holder.type() == GuiType.TASK
                && holder.payload() instanceof TaskGuiSession session
                && session.gui() == this) {
            holder.clearButtons();
            populate(inventory, context);
        }
    }

    protected static void background(Inventory inventory, org.bukkit.Material material) {
        var item = ItemBuilder.of(material).name(Component.empty()).hideAll().build();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, item);
        }
    }

    protected static void putButton(Inventory inventory, int slot, ItemStack item) {
        GuiHolder.putButton(inventory, slot, item);
    }
}
