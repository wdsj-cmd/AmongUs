package top.arcmc.amongus.listener;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.util.Keys;

/**
 * 对局内的世界/物品保护。
 *
 * 对局玩家用 ADVENTURE，但 ADVENTURE 仍能开箱子/掉物品，
 * 所以这里再做一层保护，并禁止移动会议按钮/骨头。
 */
public final class ProtectionListener implements Listener {

    private final GameManager games;

    public ProtectionListener(GameManager games) {
        this.games = games;
    }

    private boolean inGame(Player player) {
        return player != null && games.isInMatch(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (inGame(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (inGame(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        Entity entity = event.getEntity();
        if (entity instanceof Player player && inGame(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();
        if (damager instanceof Player player && inGame(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && inGame(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && inGame(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (inGame(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (inGame(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (!inGame(event.getPlayer())) {
            return;
        }
        ItemStack item = event.getItem();
        if (isGameItem(item)) {
            // 会议按钮/骨头的右键由阶段 3/4 专门处理。
            if (event.getAction().isRightClick()) {
                return;
            }
        }
        if (event.getAction() == org.bukkit.event.block.Action.PHYSICAL) {
            event.setCancelled(true);
            return;
        }
        if (event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK
                || event.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player) || !inGame(player)) {
            return;
        }
        InventoryHolder holder = event.getInventory().getHolder();
        if (!(holder instanceof GuiHolder)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !inGame(player)) {
            return;
        }
        int hotbarButton = event.getHotbarButton();
        if (isGameItem(event.getCurrentItem()) || isGameItem(event.getCursor())
                || event.getClick() == ClickType.NUMBER_KEY && hotbarButton >= 0
                && isGameItem(player.getInventory().getItem(hotbarButton))) {
            event.setCancelled(true);
        }
    }

    private static boolean isGameItem(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return false;
        }
        var container = item.getItemMeta().getPersistentDataContainer();
        return container.has(Keys.MEETING_BUTTON, PersistentDataType.BYTE)
                || container.has(Keys.KILL_BONE, PersistentDataType.BYTE)
                || container.has(Keys.SHAPESHIFT, PersistentDataType.BYTE)
                || container.has(Keys.SABOTAGE_MENU, PersistentDataType.BYTE)
                || container.has(Keys.TASK_ITEM, PersistentDataType.BYTE)
                || container.has(Keys.VENT_PREV, PersistentDataType.BYTE)
                || container.has(Keys.VENT_NEXT, PersistentDataType.BYTE)
                || container.has(Keys.VENT_EXIT, PersistentDataType.BYTE)
                || container.has(Keys.CAMERA_CONTROL, PersistentDataType.BYTE)
                || container.has(Keys.COLOR_MARKER, PersistentDataType.BYTE)
                || container.has(Keys.MAP_VIEW, PersistentDataType.BYTE);
    }
}
