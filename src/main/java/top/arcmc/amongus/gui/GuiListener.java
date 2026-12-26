package top.arcmc.amongus.gui;

import net.kyori.adventure.sound.Sound;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import top.arcmc.amongus.game.MeetingManager;
import top.arcmc.amongus.game.GuardianAngels;
import top.arcmc.amongus.sabotage.SabotageMenu;

/**
 * 插件 GUI 的点击/拖拽/关闭处理。
 *
 * Folia：InventoryClickEvent 在玩家所在区域线程触发，
 * 这里只做内存查表与调度，不跨线程操作其他玩家。
 */
public final class GuiListener implements Listener {

    private static final Sound BUTTON_SOUND = Sound.sound(org.bukkit.Sound.UI_BUTTON_CLICK,
            Sound.Source.MASTER, 0.45F, 1.0F);

    private final MainMenuGui mainMenu;
    private final SettingsGui settingsGui;
    private final RoleSettingsGui roleSettingsGui;

    public GuiListener(MainMenuGui mainMenu, SettingsGui settingsGui, RoleSettingsGui roleSettingsGui) {
        this.mainMenu = mainMenu;
        this.settingsGui = settingsGui;
        this.roleSettingsGui = roleSettingsGui;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onClick(InventoryClickEvent event) {
        GuiHolder holder = topHolder(event.getView());
        if (holder == null) {
            return;
        }
        event.setCancelled(true);
        HumanEntity human = event.getWhoClicked();
        if (!(human instanceof Player player)) {
            return;
        }
        ClickType click = event.getClick();
        boolean right = click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT;
        boolean shift = click.isShiftClick();
        int slot = event.getRawSlot();
        boolean primary = click == ClickType.LEFT || click == ClickType.RIGHT;
        boolean shifted = click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT;
        if (holder.hasButton(slot) && (primary || (shifted && holder.type() != GuiType.SABOTAGE))) {
            player.playSound(BUTTON_SOUND, Sound.Emitter.self());
        }

        switch (holder.type()) {
            case MAIN_MENU -> mainMenu.handleClick(player, slot);
            case SETTINGS -> settingsGui.handleClick(player, slot, right, shift);
            case ROLE_SETTINGS -> roleSettingsGui.handleClick(player, holder, slot, click);
            case SHAPESHIFTER -> {
                if (primary && holder.payload() instanceof top.arcmc.amongus.game.Shapeshifters.Menu menu) {
                    menu.click(player, slot);
                }
            }
            case GUARDIAN -> {
                if (primary && holder.payload() instanceof GuardianAngels.Menu menu) {
                    menu.click(player, slot);
                }
            }
            case VOTE -> {
                if (holder.payload() instanceof MeetingManager manager) {
                    manager.handleVoteClick(player, slot);
                }
            }
            case SABOTAGE -> {
                if (primary && holder.payload() instanceof SabotageMenu menu) {
                    menu.click(player, slot);
                }
            }
            case TASK -> {
                if (holder.payload() instanceof TaskGuiSession session
                        && slot >= 0 && slot < session.gui().guiSize()) {
                    session.gui().handleClick(player, slot, session.context());
                }
            }
            default -> {
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onDrag(InventoryDragEvent event) {
        GuiHolder holder = topHolder(event.getView());
        if (holder != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        GuiHolder holder = topHolder(event.getView());
        if (holder == null) {
            return;
        }
        if (holder.type() == GuiType.MAIN_MENU) {
            mainMenu.stopRefreshTask(event.getPlayer().getUniqueId());
            return;
        }
        if (holder.type() == GuiType.SABOTAGE && holder.payload() instanceof SabotageMenu menu
                && event.getPlayer() instanceof Player player) {
            menu.close(player);
        }
        if (holder.type() == GuiType.TASK
                && holder.payload() instanceof TaskGuiSession session
                && event.getPlayer() instanceof Player player) {
            session.gui().onClose(player, session.context());
            session.context().manager().onTaskGuiClosed(player);
        }
    }

    private static GuiHolder topHolder(InventoryView view) {
        if (view == null) {
            return null;
        }
        InventoryHolder holder = view.getTopInventory().getHolder();
        return holder instanceof GuiHolder gui ? gui : null;
    }
}
