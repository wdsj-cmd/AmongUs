package top.arcmc.amongus.listener;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.util.Keys;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 对局物品右键：
 * - 骨头 -> 伪装者击杀
 * - 石头按钮 -> 主动会议（阶段 4）
 */
public final class GameInteractListener implements Listener {

    private final GameManager games;
    // 右键交互和左键挥臂可能同时触发，做短时间去重，避免重复尝试击杀。
    private final Map<UUID, Long> lastKillTrigger = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastVentTrigger = new ConcurrentHashMap<>();
    // A wall click may also produce an air-use event after the first event moves the camera.
    private final Map<UUID, Long> lastMapTrigger = new ConcurrentHashMap<>();

    public GameInteractListener(GameManager games) {
        this.games = games;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInput(PlayerInputEvent event) {
        Player player = event.getPlayer();
        if (player.getGameMode() != org.bukkit.GameMode.SPECTATOR) return;
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null) room.guardians().input(player, event.getInput().isSneak());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick() || event.getAction() == Action.PHYSICAL) {
            return;
        }
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return;
        }
        ItemStack item = itemInHands(player, event.getHand());
        if (Keys.isShiftItem(item)) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) room.shapeshifters().use(player);
            return;
        }
        if (item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(Keys.MAP_VIEW, PersistentDataType.BYTE)) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) triggerMap(player, room);
            return;
        }
        if (room.cameraManager().isVentMap(player.getUniqueId())) {
            event.setCancelled(true);
            org.bukkit.NamespacedKey key = ventKey(item);
            if (key != null && event.getHand() == EquipmentSlot.HAND) triggerVent(player, room, key);
            return;
        }
        if (room.cameraManager().isWatching(player.getUniqueId())) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND && item != null && item.hasItemMeta()
                    && item.getItemMeta().getPersistentDataContainer().has(Keys.CAMERA_CONTROL, PersistentDataType.BYTE)) {
                room.cameraManager().handleSlot(player, player.getInventory().getHeldItemSlot());
            }
            return;
        }
        if (room.tryReportTargetedCorpse(player)) {
            event.setCancelled(true);
            return;
        }
        // 优先处理管道控制物品。
        org.bukkit.NamespacedKey ventKey = ventKey(item);
        if (ventKey != null) {
            event.setCancelled(true);
            triggerVent(player, room, ventKey);
            return;
        }
        if (room.ventManager().isVenting(player)) {
            // 管道内禁止击杀/开会议。
            event.setCancelled(true);
            return;
        }
        if (item != null && item.hasItemMeta()) {
            var container = item.getItemMeta().getPersistentDataContainer();
            if (container.has(Keys.SABOTAGE_MENU, PersistentDataType.BYTE)) {
                event.setCancelled(true);
                if (event.getHand() == EquipmentSlot.HAND) {
                    room.sabotage().openMenu(player);
                }
                return;
            }
            if (container.has(Keys.KILL_BONE, PersistentDataType.BYTE)) {
                event.setCancelled(true);
                triggerKill(player, room);
                return;
            }
            if (container.has(Keys.MEETING_BUTTON, PersistentDataType.BYTE)) {
                event.setCancelled(true);
                room.tryStartMeeting(player);
                return;
            }
        }
        if (event.getHand() == EquipmentSlot.HAND && event.getClickedBlock() != null
                && (room.sabotage().interactBlock(player, event.getClickedBlock())
                    || room.cameraManager().interactBlock(player, event.getClickedBlock()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) return;
        if (event.getHand() == EquipmentSlot.HAND && Keys.isShiftItem(itemInHands(player, event.getHand()))) {
            event.setCancelled(true);
            room.shapeshifters().use(player);
            return;
        }
        if (room.tryReportTargetedCorpse(player)) {
            event.setCancelled(true);
            return;
        }
        // 直接右键玩家或监控假体时可能只有实体交互事件。仍由 tryKill 复查距离、视线和冷却。
        if (event.getRightClicked() != player && Keys.isKillBone(itemInHands(player, event.getHand()))
                && room.isParticipantBody(event.getRightClicked())) {
            event.setCancelled(true);
            triggerKill(player, room);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        onInteractEntity(event);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent || !event.hasChangedPosition()) {
            return;
        }
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null && room.shapeshifters().locked(player.getUniqueId())) {
            var from = event.getFrom();
            var to = event.getTo();
            event.setTo(new org.bukkit.Location(from.getWorld(), from.getX(), from.getY(), from.getZ(),
                    to.getYaw(), to.getPitch()));
            return;
        }
        if (room != null && (room.keepInsideMap(player, event.getTo())
                || room.sabotage().onMove(player, event.getFrom(), event.getTo(), false))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBoundaryTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null && room.keepInsideMap(player, event.getTo())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null) {
            room.sabotage().onMove(player, event.getFrom(), event.getTo(), true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTrackCameraBody(PlayerTrackEntityEvent event) {
        if (!(event.getEntity() instanceof Mannequin body)) {
            return;
        }
        String map = body.getPersistentDataContainer().get(Keys.CAMERA_BODY_ROOM, PersistentDataType.STRING);
        if (map == null) {
            return;
        }
        GameRoom room = games.gameOf(event.getPlayer().getUniqueId());
        if (room == null || !room.map().id().equals(map)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null) {
            long chunkKey = event.getChunk().getChunkKey();
            room.sabotage().onChunkSent(player, chunkKey);
            room.ventManager().onViewerChunk(player, event.getWorld(), chunkKey, true);
            room.cameraManager().onChunk(player, event.getWorld(), chunkKey, true);
        }
    }

    @EventHandler
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null) {
            long chunkKey = event.getChunk().getChunkKey();
            room.sabotage().onChunkUnsent(player, chunkKey);
            room.shapeshifters().onChunkUnsent(player, event.getWorld(), chunkKey);
            room.ventManager().onViewerChunk(player, event.getWorld(), chunkKey, false);
            room.cameraManager().onChunk(player, event.getWorld(), chunkKey, false);
        }
    }

    /**
     * 左键攻击/挥臂也可以触发骨头击杀。
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onAnimation(PlayerAnimationEvent event) {
        if (event.getAnimationType() != PlayerAnimationType.ARM_SWING) {
            return;
        }
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return;
        }
        if (room.cameraManager().isWatching(player.getUniqueId()) && !room.cameraManager().isVentMap(player.getUniqueId())) {
            return;
        }
        org.bukkit.NamespacedKey ventKey = ventKeyInHands(player);
        if (ventKey != null) {
            triggerVent(player, room, ventKey);
            return;
        }
        if (room.ventManager().isVenting(player) || !hasKillBone(player)) {
            return;
        }
        triggerKill(player, room);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastKillTrigger.remove(event.getPlayer().getUniqueId());
        lastVentTrigger.remove(event.getPlayer().getUniqueId());
        lastMapTrigger.remove(event.getPlayer().getUniqueId());
    }

    private void triggerMap(Player player, GameRoom room) {
        long now = System.nanoTime();
        Long previous = lastMapTrigger.put(player.getUniqueId(), now);
        if (previous == null || now - previous >= 250_000_000L) {
            room.cameraManager().toggleMap(player);
        }
    }

    private void triggerVent(Player player, GameRoom room, org.bukkit.NamespacedKey key) {
        long now = System.currentTimeMillis();
        Long previous = lastVentTrigger.put(player.getUniqueId(), now);
        if (previous != null && now - previous < 150L) {
            return;
        }
        room.ventManager().handleItem(player, key);
    }

    private static org.bukkit.NamespacedKey ventKeyInHands(Player player) {
        org.bukkit.NamespacedKey main = ventKey(player.getInventory().getItemInMainHand());
        if (main != null) {
            return main;
        }
        return ventKey(player.getInventory().getItemInOffHand());
    }

    private static org.bukkit.NamespacedKey ventKey(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return null;
        }
        return ventKey(item.getItemMeta().getPersistentDataContainer());
    }

    private static org.bukkit.NamespacedKey ventKey(
            org.bukkit.persistence.PersistentDataContainer container) {
        if (container.has(Keys.VENT_EXIT, PersistentDataType.BYTE)) {
            return Keys.VENT_EXIT;
        }
        if (container.has(Keys.VENT_PREV, PersistentDataType.BYTE)) {
            return Keys.VENT_PREV;
        }
        if (container.has(Keys.VENT_NEXT, PersistentDataType.BYTE)) {
            return Keys.VENT_NEXT;
        }
        return null;
    }

    private void triggerKill(Player player, GameRoom room) {
        long now = System.currentTimeMillis();
        Long previous = lastKillTrigger.get(player.getUniqueId());
        if (previous != null && now - previous < 120L) {
            return;
        }
        lastKillTrigger.put(player.getUniqueId(), now);
        room.tryKill(player);
    }

    private static boolean hasKillBone(Player player) {
        return Keys.isKillBone(player.getInventory().getItemInMainHand())
                || Keys.isKillBone(player.getInventory().getItemInOffHand());
    }

    private static ItemStack itemInHands(Player player, EquipmentSlot hand) {
        if (hand == EquipmentSlot.OFF_HAND) {
            ItemStack off = player.getInventory().getItemInOffHand();
            if (off != null && !off.getType().isAir()) {
                return off;
            }
        }
        return player.getInventory().getItemInMainHand();
    }
}
