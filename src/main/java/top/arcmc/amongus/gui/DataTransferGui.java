package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.task.TaskContext;

import java.util.List;

/** A visual view of TaskManager's transfer timer; closing cancels only this GUI's hold. */
public final class DataTransferGui extends TaskGui {
    private int elapsed;
    private int required;

    public DataTransferGui(Messages messages, int seconds) {
        super(messages);
        required = (int)Math.min(Integer.MAX_VALUE, Math.max(1L, seconds) * 20L);
    }

    @Override protected int size() { return 45; }

    private String action(TaskContext context) {
        return messages.text(context.task().step() == 1 ? "task.data-transfer.download" : "task.data-transfer.upload");
    }

    @Override protected Component title(TaskContext context) {
        return messages.component("task.data-transfer.title", "action", action(context));
    }

    @Override protected void populate(Inventory inventory, TaskContext context) {
        background(inventory, Material.BLACK_STAINED_GLASS_PANE);
        int filled = (int)Math.min(21L, (long)elapsed * 21 / required);
        int percent = (int)Math.min(100L, (long)elapsed * 100 / required);
        int seconds = (int)Math.max(0L, ((long)required - elapsed + 19) / 20);
        var red = ItemBuilder.of(Material.RED_STAINED_GLASS_PANE)
                .name(messages.component("task.data-transfer.pending")).hideAll().build();
        var green = ItemBuilder.of(Material.LIME_STAINED_GLASS_PANE)
                .name(messages.component("task.data-transfer.transferred")).hideAll().build();
        for (int index = 0; index < 21; index++) {
            inventory.setItem(10 + index / 7 * 9 + index % 7, index < filled ? green : red);
        }
        inventory.setItem(4, ItemBuilder.of(Material.CLOCK)
                .name(messages.component(elapsed >= required ? "task.data-transfer.complete" : "task.data-transfer.status",
                        "action", action(context), "percent", String.valueOf(percent)))
                .lore(List.of(messages.component("task.data-transfer.time", "seconds", String.valueOf(seconds)),
                        messages.component("task.data-transfer.close-hint"))).hideAll().build());
    }

    @Override protected boolean onOpened(Player player, TaskContext context) {
        return context.manager().beginDataTransferGui(player, context.task(), this);
    }

    public boolean isOpen(Player player) {
        return player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder
                && holder.payload() instanceof TaskGuiSession session && session.gui() == this;
    }

    public void update(Player player, TaskContext context, int elapsed, int required) {
        this.required = Math.max(1, required);
        this.elapsed = Math.max(0, Math.min(elapsed, this.required));
        refresh(player, context);
    }

    public void closeIfOpen(Player player) {
        if (isOpen(player)) player.closeInventory();
    }

    @Override public void handleClick(Player player, int slot, TaskContext context) {
        // Progress is driven exclusively by the timer, never by clicking panes.
    }

    @Override public void onClose(Player player, TaskContext context) {
        context.manager().cancelDataTransferGui(player, this);
    }
}
