package top.arcmc.amongus.vent;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.FreezeController;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.HotbarSnapshot;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.map.VentConfig;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.packet.VirtualEntity;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.util.Keys;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 伪装者管道系统（每局一个实例）。
 *
 * - 所有伪装者开局后看到管道入口高亮（每人独立发包实体）；
 * - 右键入口进入：原地冻结、对其他人隐身、快捷栏只显示离开和可用的切换物品；
 * - 进入后只高亮相连管道，弩=上一个、箭=下一个、铁门=离开；
 * - 会议开始、死亡、掉线、对局结束都会强制退出并恢复物品/可见性。
 */
public final class VentManager {

    private static final int SLOT_EXIT = 0;
    private static final int SLOT_PREV = 1;
    private static final int SLOT_NEXT = 2;

    private record Visual(VirtualEntity display, VirtualEntity hitbox, long chunkKey) {
        void show(Player viewer) {
            display.spawnFor(viewer);
            if (hitbox != null) {
                hitbox.spawnFor(viewer);
            }
        }

        void hide(Player viewer) {
            display.destroyFor(viewer);
            if (hitbox != null) {
                hitbox.destroyFor(viewer);
            }
        }
    }

    private static final class Session {
        private String ventId;
        private volatile List<String> targets;
        // 每个管道各自的“下一个/上一个”循环位置，回到同一管道时可以继续往后选。
        private final Map<String, Integer> nextIndex = new java.util.HashMap<>();
        private final Map<String, Integer> prevIndex = new java.util.HashMap<>();
        private volatile long lastTravelAt;
        private final HotbarSnapshot hotbar;

        private Session(String ventId, List<String> targets, PlayerInventory inventory) {
            this.ventId = ventId;
            this.targets = targets;
            this.hotbar = new HotbarSnapshot(inventory);
        }
    }

    private final GameRoom room;
    private final JavaPlugin plugin;
    private final AmongusMap map;
    private final Messages messages;
    private final PluginConfig config;
    private final SchedulerAdapter scheduler;
    private final VirtualEntityManager entities;
    private final PlayerVisibility visibility;
    private final FreezeController freeze;
    private final VentClickRegistry clicks;

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, List<Visual>> highlights = new ConcurrentHashMap<>();

    public VentManager(GameRoom room, JavaPlugin plugin, AmongusMap map, Messages messages, PluginConfig config,
                       SchedulerAdapter scheduler, VirtualEntityManager entities,
                       PlayerVisibility visibility, FreezeController freeze,
                       VentClickRegistry clicks) {
        this.room = room;
        this.plugin = plugin;
        this.map = map;
        this.messages = messages;
        this.config = config;
        this.scheduler = scheduler;
        this.entities = entities;
        this.visibility = visibility;
        this.freeze = freeze;
        this.clicks = clicks;
    }

    public boolean isVenting(UUID playerId) {
        return playerId != null && sessions.containsKey(playerId);
    }

    public boolean isVenting(Player player) {
        return player != null && isVenting(player.getUniqueId());
    }

    public Location currentLocation(UUID id) {
        Session session = sessions.get(id);
        VentConfig vent = session == null ? null : map.vent(session.ventId);
        return vent == null || map.world() == null ? null : vent.toPlayerLocation(map.world());
    }

    // ==================================================================================
    // 进入 / 移动 / 离开
    // ==================================================================================

    /**
     * 右键管道入口进入管道。
     */
    public void enter(Player player, String ventId) {
        if (player == null || ventId == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (sessions.containsKey(playerId)) {
            return;
        }
        PlayerGameState state = room.participant(playerId);
        if (room.state() != GameState.PLAYING || state == null
                || state.isDead() || state.isOffline() || state.role().faction() != Faction.IMPOSTOR
                || room.cameraManager().isWatching(playerId) || room.shapeshifters().locked(playerId)) {
            player.sendActionBar(messages.chat("vent.not-allowed"));
            return;
        }
        VentConfig vent = map.vent(ventId);
        World world = map.world();
        if (vent == null || world == null) {
            return;
        }
        Location location = vent.toPlayerLocation(world);
        if (player.getWorld() != world
                || player.getEyeLocation().distanceSquared(vent.toEntranceLocation(world)) > 25.0D) {
            return;
        }

        PlayerInventory inventory = player.getInventory();
        Session session = new Session(ventId, targetsFor(ventId), inventory);
        sessions.put(playerId, session);
        // 进入管道后由管道系统管理可见性，距离限制不再干预该玩家。
        room.visionController().onTargetUnavailable(playerId);

        // 对除自己以外的所有在线玩家隐身。
        List<Player> viewers = new ArrayList<>(Bukkit.getOnlinePlayers());
        viewers.remove(player);
        visibility.hideFrom(player, viewers);

        // 留在管道口并冻结，不改变游戏模式。
        freeze.freeze(player, location);
        freeze.teleport(player, location, ignored -> {
        });

        HotbarSnapshot.clearAfter(inventory, SLOT_NEXT);
        inventory.setHeldItemSlot(SLOT_EXIT);
        updateVentItems(inventory, session);
        room.cameraManager().giveMapItem(player, 3);

        refresh(state);
        playEffect(location);
        playVentSound(player, config.ventEntrySound());
        player.sendActionBar(messages.chat("vent.entered"));
        plugin.getLogger().fine("[Vent] " + player.getName() + " 进入管道 " + ventId);
    }

    /**
     * 通过弩/箭移动到上一个/下一个相连管道。
     */
    public void travel(Player player, int direction) {
        if (player == null) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !room.cameraManager().canTravelVent(player.getUniqueId())) {
            return;
        }
        // 防止连点重复传送、重复播放特效。
        long now = System.currentTimeMillis();
        if (now - session.lastTravelAt < 300L) {
            return;
        }
        session.lastTravelAt = now;
        List<String> options = session.targets;
        if (options.isEmpty()) {
            player.sendActionBar(messages.chat("vent.no-target"));
            return;
        }
        int size = options.size();
        int index;
        if (direction > 0) {
            index = Math.floorMod(session.nextIndex.getOrDefault(session.ventId, 0), size);
            session.nextIndex.put(session.ventId, Math.floorMod(index + 1, size));
        } else {
            index = Math.floorMod(session.prevIndex.getOrDefault(session.ventId, size - 1), size);
            session.prevIndex.put(session.ventId, Math.floorMod(index - 1, size));
        }
        String targetId = options.get(index);
        VentConfig target = map.vent(targetId);
        World world = map.world();
        if (target == null || world == null) {
            return;
        }
        Location destination = target.toPlayerLocation(world);
        session.ventId = targetId;
        // 到达新管道后必须切换到“新管道自己的相连列表”，否则会一直只在原列表里循环。
        session.targets = targetsFor(targetId);
        // 管道内部移动不再播放特效；只有进入和离开管道时有特效。
        if (room.cameraManager().isVentMap(player.getUniqueId())) {
            room.cameraManager().updateVentBeacon(player);
        } else {
            freeze.teleport(player, destination, ignored -> {});
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null) {
            refresh(state);
        }
        // 物品名称随新管道刷新，直接显示下一次会去哪个管道。
        updateVentItems(player.getInventory(), session);
        player.sendActionBar(messages.chat("vent.travel", "vent", target.shownName()));
    }

    /**
     * 离开管道，回到当前所在管道口。
     */
    public void exit(Player player, boolean effect) {
        if (player == null) {
            return;
        }
        if (room.cameraManager().isVentMap(player.getUniqueId())) {
            if (effect && room.state() == GameState.PLAYING) {
                room.cameraManager().returnToConsole(player, () -> exit(player, effect));
            } else {
                room.cameraManager().stopForTransition(player, () -> exit(player, effect));
            }
            return;
        }
        Session session = sessions.remove(player.getUniqueId());
        if (session == null) {
            return;
        }
        freeze.unfreeze(player);
        session.hotbar.restore(player.getInventory());
        visibility.showToAllOnline(player);

        PlayerGameState state = room.participant(player.getUniqueId());
        if (state != null && state.role().faction() == Faction.IMPOSTOR && !state.isDead()) {
            refresh(state);
        } else {
            clearFor(player.getUniqueId());
        }
        if (effect) {
            playEffect(player.getLocation());
            playVentSound(player, config.ventExitSound());
        }
        player.sendActionBar(messages.chat("vent.exited"));
        plugin.getLogger().fine("[Vent] " + player.getName() + " 离开管道 " + session.ventId);
    }

    public void exitAll(boolean effect) {
        for (UUID playerId : new ArrayList<>(sessions.keySet())) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                sessions.remove(playerId);
                clearFor(playerId);
                continue;
            }
            if (scheduler.isOwnedByCurrentRegion(player)) {
                exit(player, effect);
            } else {
                scheduler.runAtEntity(player, () -> exit(player, effect));
            }
        }
    }

    /**
     * 弩、箭和铁门的物品触发。key 为 null 表示忽略。
     */
    public void handleItem(Player player, NamespacedKey key) {
        if (player == null || key == null || !isVenting(player)) {
            return;
        }
        if (Keys.VENT_EXIT.equals(key)) {
            exit(player, true);
        } else if (Keys.VENT_PREV.equals(key)) {
            travel(player, -1);
        } else if (Keys.VENT_NEXT.equals(key)) {
            travel(player, 1);
        }
    }

    // ==================================================================================
    // 高亮
    // ==================================================================================

    public void refreshAll() {
        for (PlayerGameState state : room.participantStates()) {
            if (state.role().faction() == Faction.IMPOSTOR && !state.isDead() && !state.isOffline()) {
                refresh(state);
            }
        }
    }

    public void refresh(PlayerGameState state) {
        if (state == null) {
            return;
        }
        UUID playerId = state.playerId();
        if (room.state() != GameState.PLAYING
                || state.role().faction() != Faction.IMPOSTOR
                || state.isDead()
                || state.isOffline()) {
            clearFor(playerId);
            return;
        }
        Player player = state.player();
        if (player == null) {
            clearFor(playerId);
            return;
        }
        if (scheduler.isOwnedByCurrentRegion(player)) {
            buildHighlights(state, player);
        } else {
            scheduler.runAtEntity(player, () -> buildHighlights(state, player));
        }
    }

    private void buildHighlights(PlayerGameState state, Player player) {
        clearFor(state.playerId());
        if (!player.isOnline() || room.state() != GameState.PLAYING || state.isOffline()
                || state.isDead() || state.role().faction() != Faction.IMPOSTOR
                || room.participant(state.playerId()) != state || player.getWorld() != map.world()) {
            return;
        }
        Session session = sessions.get(state.playerId());
        if (session == null) {
            for (VentConfig vent : map.vents()) {
                addVisual(state.playerId(), player, vent, true);
            }
            return;
        }
        // 在管道内：只高亮能去的相连管道，不提供入口交互。
        for (String ventId : session.targets) {
            VentConfig vent = map.vent(ventId);
            if (vent != null) {
                addVisual(state.playerId(), player, vent, false);
            }
        }
    }

    private void addVisual(UUID ownerId, Player viewer, VentConfig vent, boolean interaction) {
        World world = map.world();
        if (world == null) {
            return;
        }
        Location location = vent.toEntranceLocation(world);
        VirtualEntity display = entities.create(EntityTypes.BLOCK_DISPLAY, location, displayMetadata());
        VirtualEntity hitbox = null;
        if (interaction) {
            hitbox = entities.create(EntityTypes.SLIME, location, slimeMetadata());
            clicks.register(hitbox.entityId(), new VentClickRegistry.VentClick(ownerId, room, vent.id()));
        }
        long chunkKey = org.bukkit.Chunk.getChunkKey(location);
        Visual visual = new Visual(display, hitbox, chunkKey);
        highlights.computeIfAbsent(ownerId, ignored -> new ArrayList<>()).add(visual);
        if (viewer.isChunkSent(chunkKey)) {
            visual.show(viewer);
        }
    }

    public void onViewerChunk(Player viewer, World world, long chunkKey, boolean sent) {
        if (world != map.world() || !highlights.containsKey(viewer.getUniqueId())) {
            return;
        }
        scheduler.runAtEntity(viewer, () -> {
            if (!viewer.isOnline() || viewer.getWorld() != world) {
                return;
            }
            for (Visual visual : highlights.getOrDefault(viewer.getUniqueId(), List.of())) {
                if (visual.chunkKey() == chunkKey) {
                    if (sent && viewer.isChunkSent(chunkKey)) {
                        visual.show(viewer);
                    } else if (!sent) {
                        visual.hide(viewer);
                    }
                }
            }
        });
    }

    private static List<EntityData<?>> displayMetadata() {
        int trapdoor = SpigotConversionUtil.fromBukkitBlockData(Material.IRON_TRAPDOOR.createBlockData()).getGlobalId();
        return List.of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x40),
                new EntityData<>(11, EntityDataTypes.VECTOR3F, new Vector3f(-0.5F, 0.02F, -0.5F)),
                new EntityData<>(22, EntityDataTypes.INT, 0x55FF55),
                new EntityData<>(23, EntityDataTypes.BLOCK_STATE, trapdoor)
        );
    }

    private static List<EntityData<?>> slimeMetadata() {
        // Invisible hitbox, silent, no gravity, no AI, sized to the trapdoor.
        return List.of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20),
                new EntityData<>(4, EntityDataTypes.BOOLEAN, true),
                new EntityData<>(5, EntityDataTypes.BOOLEAN, true),
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 0x01),
                // 26.2 introduced AbstractCubeMob and moved slime size from index 16 to 18.
                new EntityData<>(PacketEvents.getAPI().getServerManager().getVersion()
                        .isNewerThanOrEquals(ServerVersion.V_26_2) ? 18 : 16, EntityDataTypes.INT, 2)
        );
    }

    public void clearFor(UUID ownerId) {
        List<Visual> list = highlights.remove(ownerId);
        if (list == null) {
            return;
        }
        for (Visual visual : list) {
            if (visual.display() != null) {
                entities.destroy(visual.display());
            }
            if (visual.hitbox() != null) {
                clicks.remove(visual.hitbox().entityId());
                entities.destroy(visual.hitbox());
            }
        }
    }

    public void clearHighlights() {
        for (UUID ownerId : new ArrayList<>(highlights.keySet())) {
            clearFor(ownerId);
        }
    }

    /**
     * 对局结束 / 插件禁用：退出所有管道并清理高亮与点击注册。
     */
    public void clearAll() {
        exitAll(false);
        clearHighlights();
        clicks.clearRoom(room);
    }

    // ==================================================================================
    // 生命周期
    // ==================================================================================

    public void onPlayerDeath(PlayerGameState state) {
        if (state == null) {
            return;
        }
        Player player = state.player();
        if (player != null) {
            exit(player, false);
        }
        clearFor(state.playerId());
    }

    public void onQuit(Player player) {
        if (player == null) {
            return;
        }
        exit(player, false);
        clearFor(player.getUniqueId());
    }

    public void onReconnect(PlayerGameState state) {
        refresh(state);
    }

    /**
     * 重连/新加入的查看者需要重新隐藏当前正在管道里的伪装者，否则会看到管道里的玩家。
     */
    public void hideVentingFrom(Player viewer) {
        if (viewer == null) {
            return;
        }
        for (UUID playerId : new ArrayList<>(sessions.keySet())) {
            Player venting = Bukkit.getPlayer(playerId);
            if (venting != null && venting.isOnline() && !venting.equals(viewer)) {
                visibility.hideFrom(venting, List.of(viewer));
            }
        }
    }

    /**
     * 当前管道可去的出口列表（过滤自身，避免原地传送/重复刷特效）。
     */
    private List<String> targetsFor(String ventId) {
        List<String> result = new ArrayList<>();
        for (String linked : map.ventLinks(ventId)) {
            if (linked != null && !linked.equals(ventId) && !result.contains(linked)) {
                result.add(linked);
            }
        }
        return List.copyOf(result);
    }

    /**
     * 按退出、上一处、下一处紧凑排列。只有一个目的地时用箭表示。
     */
    private void updateVentItems(PlayerInventory inventory, Session session) {
        List<String> options = session.targets;
        inventory.setItem(SLOT_EXIT, ventItem(Material.IRON_DOOR,
                messages.component("vent.item-exit"), "vent.item-exit-lore", Keys.VENT_EXIT));
        ItemStack next = options.isEmpty() ? null : ventItem(Material.ARROW,
                destinationLabel(session, options, 1), "vent.item-next-lore", Keys.VENT_NEXT);
        boolean multipleDestinations = options.size() > 1;
        inventory.setItem(SLOT_PREV, multipleDestinations ? ventItem(Material.CROSSBOW,
                destinationLabel(session, options, -1), "vent.item-prev-lore", Keys.VENT_PREV) : next);
        inventory.setItem(SLOT_NEXT, multipleDestinations ? next : null);
        int lastControl = Math.min(SLOT_NEXT, options.size());
        if (inventory.getHeldItemSlot() > lastControl) {
            inventory.setHeldItemSlot(lastControl);
        }
    }

    private Component destinationLabel(Session session, List<String> options, int direction) {
        int size = options.size();
        int index = direction > 0
                ? Math.floorMod(session.nextIndex.getOrDefault(session.ventId, 0), size)
                : Math.floorMod(session.prevIndex.getOrDefault(session.ventId, size - 1), size);
        String id = options.get(index);
        VentConfig vent = map.vent(id);
        String name = vent == null ? id : vent.shownName();
        return messages.component(direction > 0 ? "vent.item-next" : "vent.item-prev",
                "vent", name);
    }

    private ItemStack ventItem(Material material, Component displayName, String loreKey, NamespacedKey key) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Text.upright(displayName));
            meta.lore(List.of(Text.upright(messages.component(loreKey))));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
            meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
        }
        return item;
    }

    private void playVentSound(Player player, Sound sound) {
        if (sound.volume() > 0) {
            player.playSound(sound, Sound.Emitter.self());
        }
    }

    private void playEffect(Location location) {
        if (location == null || location.getWorld() == null) {
            return;
        }
        World world = location.getWorld();
        Location center = location.clone().add(0.0D, 1.0D, 0.0D);
        world.spawnParticle(Particle.PORTAL, center, 25, 0.4D, 0.8D, 0.4D, 0.1D);
        world.spawnParticle(Particle.END_ROD, center, 10, 0.3D, 0.6D, 0.3D, 0.02D);
    }
}
