package top.arcmc.amongus.game;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.packet.PacketEffects;
import top.arcmc.amongus.packet.PlayerWorldBorder;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.storage.MatchRepository;
import top.arcmc.amongus.storage.OfflineInventoryStore;

import java.io.IOException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;

/**
 * 玩家状态兜底重置（参考 MeowsHideAndSeek 的 PlayerStateResetter）。
 *
 * 对局中会写入无敌/旁观/速度/重力/失明等状态；
 * 如果玩家掉线、崩溃或服务器异常，快照可能来不及恢复。
 * 因此：
 * - 每次进服且不在对局中时，延迟 1 tick 自动重置一次；
 * - debug resetplayer 可主动移出对局并重置。
 */
public final class PlayerStateResetter {

    private final Amongus plugin;
    private final GameManager games;
    private final SchedulerAdapter scheduler;
    private final MatchRepository matchRepository;

    private final OfflineInventoryStore offlineInventory = OfflineInventoryStore.forServer();
    private final NamespacedKey storedCursor;
    private final Object[] loginLocks = new Object[64];
    private final ConcurrentHashMap<UUID, Set<SocketAddress>> connections = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Map<Object, BooleanSupplier>> legacyConnections = new ConcurrentHashMap<>();
    private final Set<UUID> offlineAttempts = ConcurrentHashMap.newKeySet();
    private final Set<UUID> deferredCursors = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Player> primaryRestores = new ConcurrentHashMap<>();

    public PlayerStateResetter(Amongus plugin, GameManager games, SchedulerAdapter scheduler,
                               MatchRepository matchRepository) {
        this.plugin = plugin;
        this.games = games;
        this.scheduler = scheduler;
        this.matchRepository = matchRepository;
        storedCursor = new NamespacedKey(plugin, OfflineInventoryStore.CURSOR_KEY);
        Arrays.setAll(loginLocks, ignored -> new Object());
    }

    public void beginConnection(UUID uuid, SocketAddress address) {
        synchronized (loginLock(uuid)) {
            connections.compute(uuid, (key, active) -> {
                Set<SocketAddress> sockets = active == null ? new HashSet<>() : active;
                sockets.add(address);
                return sockets;
            });
        }
    }

    public void endConnection(UUID uuid, SocketAddress address) {
        connections.computeIfPresent(uuid, (key, active) -> {
            active.remove(address);
            return active.isEmpty() ? null : active;
        });
        afterConnectionClose(uuid);
    }

    public void beginLegacyConnection(UUID uuid, Object identity, BooleanSupplier isConnected) {
        synchronized (loginLock(uuid)) {
            legacyConnections.compute(uuid, (key, active) -> {
                Map<Object, BooleanSupplier> tracked = active == null ? new IdentityHashMap<>() : active;
                // A synthetic event without a native connection cannot authorize an offline write.
                tracked.put(identity == null ? new Object() : identity, isConnected == null ? () -> true : isConnected);
                return tracked;
            });
        }
    }

    public void onLegacyConnectionClose(UUID uuid) {
        // IP-only events can belong to another rejected attempt. Check actual connection state.
        afterConnectionClose(uuid);
    }

    private void afterConnectionClose(UUID uuid) {
        Player previous = primaryRestores.get(uuid);
        if (previous != null && !previous.isOnline()) {
            primaryRestores.remove(uuid, previous);
        }
        if (plugin.isEnabled()) {
            scheduler.runAsyncLater(() -> {
                synchronized (loginLock(uuid)) { hasLiveLegacyConnection(uuid); }
                tryOfflineRecovery(uuid);
            }, 2L);
        }
    }

    /** Called under loginLock, including immediately before offline file writes. */
    private boolean hasLiveLegacyConnection(UUID uuid) {
        Map<Object, BooleanSupplier> tracked = legacyConnections.get(uuid);
        if (tracked == null) return false;
        tracked.values().removeIf(connected -> {
            try { return !connected.getAsBoolean(); }
            catch (RuntimeException unavailable) { return false; }
        });
        if (!tracked.isEmpty()) return true;
        legacyConnections.remove(uuid, tracked);
        return false;
    }

    private Object loginLock(UUID uuid) {
        return loginLocks[Math.floorMod(uuid.hashCode(), loginLocks.length)];
    }

    public void recoverFinishedMatch(long matchId) {
        if (matchId > 0) {
            queueCompletedRecoveries(matchId);
        }
    }

    public void retryPendingRecoveries() {
        // A disconnect during async pre-login may not emit the old close event at all.
        if (!legacyConnections.isEmpty()) {
            scheduler.runAsync(() -> {
                for (UUID uuid : legacyConnections.keySet()) {
                    synchronized (loginLock(uuid)) { hasLiveLegacyConnection(uuid); }
                }
            });
        }
        queueCompletedRecoveries(0L);
        for (UUID uuid : deferredCursors) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) {
                deferredCursors.remove(uuid);
            } else {
                scheduler.runAtEntity(player, () -> {
                    try {
                        if (canRecoverOnline(player) && deliverStoredCursor(player)) {
                            player.saveData();
                        }
                    } catch (RuntimeException error) {
                        logRecoveryFailure("光标物品仍待归还", uuid, error);
                    }
                });
            }
        }
    }

    private void queueCompletedRecoveries(long matchId) {
        if (!plugin.isEnabled()) {
            return;
        }
        matchRepository.findPendingInventoryPlayers(matchId).whenComplete((players, error) -> {
            if (error != null) {
                logRecoveryFailure("查询结算待恢复背包失败", null, error);
                return;
            }
            if (!plugin.isEnabled()) {
                return;
            }
            for (UUID uuid : players) {
                Player online = Bukkit.getPlayer(uuid);
                if (online == null) {
                    tryOfflineRecovery(uuid);
                } else {
                    recoverOnline(online, false);
                }
            }
        });
    }

    private void tryOfflineRecovery(UUID uuid) {
        if (!plugin.isEnabled() || !offlineAttempts.add(uuid)) {
            return;
        }
        matchRepository.findPendingInventory(uuid)
                .thenComposeAsync(snapshot -> {
                    if (snapshot == null || snapshot.inventorySavedOffline()) {
                        return CompletableFuture.completedFuture(null);
                    }
                    synchronized (loginLock(uuid)) {
                        if (connections.containsKey(uuid) || hasLiveLegacyConnection(uuid)
                                || Bukkit.getPlayer(uuid) != null || games.isInMatch(uuid)) {
                            return CompletableFuture.completedFuture(null);
                        }
                        try {
                            if (offlineInventory.restore(snapshot, matchRepository.inventoryReceiptKey())) {
                                return matchRepository.markInventorySavedOffline(snapshot.matchId(), uuid);
                            }
                            return CompletableFuture.completedFuture(null);
                        } catch (IOException error) {
                            return CompletableFuture.failedFuture(error);
                        }
                    }
                }, this::runRecoveryAsync)
                .whenComplete((ignored, error) -> {
                    offlineAttempts.remove(uuid);
                    if (error != null && plugin.isEnabled()) {
                        logRecoveryFailure("离线背包仍待恢复", uuid, error);
                    }
                });
    }

    private void runRecoveryAsync(Runnable task) {
        if (!plugin.isEnabled()) {
            throw new RejectedExecutionException("AmongUs is disabled");
        }
        scheduler.runAsync(task);
    }

    public void reserveOnlineRestore(Player player) {
        primaryRestores.put(player.getUniqueId(), player);
    }

    public void releaseOnlineRestore(Player player) {
        primaryRestores.remove(player.getUniqueId(), player);
    }

    boolean canApplyPrimaryRestore(Player player) {
        return player.isOnline() && !games.isInMatch(player.getUniqueId());
    }

    // Called on the player's entity thread once the in-memory snapshot has been reapplied.
    public void completeOnlineRestore(Player player, CompletableFuture<Long> record) {
        if (record == null) {
            releaseOnlineRestore(player);
            return;
        }
        if (record.isDone() && !record.isCompletedExceptionally() && !record.isCancelled()) {
            saveRestoredInventory(player, record.getNow(0L));
            return;
        }
        record.whenComplete((matchId, error) -> {
            if (error != null || matchId == null || !plugin.isEnabled()) {
                releaseOnlineRestore(player);
            } else {
                scheduler.runAtEntity(player, () -> saveRestoredInventory(player, matchId));
            }
        });
    }

    private void saveRestoredInventory(Player player, long matchId) {
        UUID uuid = player.getUniqueId();
        if (!player.isOnline() || matchId <= 0) {
            releaseOnlineRestore(player);
            return;
        }
        try {
            var data = player.getPersistentDataContainer();
            String receiptKey = matchRepository.inventoryReceiptKey();
            var matchReceipt = new NamespacedKey(plugin, receiptKey);
            Long receipt = data.get(matchReceipt, PersistentDataType.LONG);
            if (receipt != null && receipt > matchId) {
                releaseOnlineRestore(player);
                return;
            }
            data.set(matchReceipt, PersistentDataType.LONG, matchId);
            player.saveData();
            CompletableFuture.supplyAsync(() -> {
                try {
                    return offlineInventory.hasReceipt(uuid, matchId, receiptKey);
                } catch (IOException error) {
                    throw new CompletionException(error);
                }
            }, this::runRecoveryAsync).thenCompose(saved -> saved
                    ? matchRepository.markInventoryRestored(matchId, uuid)
                    : CompletableFuture.failedFuture(new IOException("玩家存档尚未保存恢复标记")))
                    .whenComplete((ignored, error) -> {
                        releaseOnlineRestore(player);
                        if (error != null && plugin.isEnabled()) {
                            logRecoveryFailure("背包已恢复到在线玩家，存档确认仍待重试", uuid, error);
                        }
                    });
        } catch (RuntimeException error) {
            releaseOnlineRestore(player);
            logRecoveryFailure("保存在线背包失败", uuid, error);
        }
    }

    /** 仍在对局中的重连按 GameRoom 的原有规则处理。 */
    public void restorePendingOnJoin(Player player) {
        if (player != null) {
            scheduler.runAtEntityLater(player, () -> recoverOnline(player, true), 1L);
        }
    }

    void retryOnlineRecovery(Player player) {
        scheduler.runAtEntityLater(player, () -> recoverOnline(player, false), 1L);
    }

    private boolean canRecoverOnline(Player player) {
        UUID uuid = player.getUniqueId();
        return canApplyPrimaryRestore(player) && primaryRestores.get(uuid) != player;
    }

    private void recoverOnline(Player player, boolean resetIfMissing) {
        if (!canRecoverOnline(player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        matchRepository.findPendingInventory(uuid).whenComplete((snapshot, error) -> {
            if (error != null) {
                logRecoveryFailure("查询待恢复背包失败", uuid, error);
                return;
            }
            if (!plugin.isEnabled()) {
                return;
            }
            scheduler.runAtEntity(player, () -> {
                if (!canRecoverOnline(player)) {
                    return;
                }
                try {
                    if (snapshot == null) {
                        if (resetIfMissing) {
                            resetNow(player);
                        }
                        if (deliverStoredCursor(player)) {
                            player.saveData();
                        }
                        return;
                    }
                    var receiptKey = new NamespacedKey(plugin, matchRepository.inventoryReceiptKey());
                    Long receipt = player.getPersistentDataContainer().get(receiptKey, PersistentDataType.LONG);
                    if (receipt != null && receipt > snapshot.matchId()) {
                        return;
                    }
                    boolean alreadySaved = receipt != null && receipt.longValue() == snapshot.matchId();
                    PlayerSnapshot.restorePersistent(player, snapshot, scheduler, !alreadySaved);
                    deliverStoredCursor(player);
                    PacketEffects.clear(player);
                    PlayerWorldBorder.reset(player);
                    reserveOnlineRestore(player);
                    saveRestoredInventory(player, snapshot.matchId());
                } catch (RuntimeException failure) {
                    logRecoveryFailure("在线背包仍待恢复", uuid, failure);
                }
            });
        });
    }

    private boolean deliverStoredCursor(Player player) {
        var data = player.getPersistentDataContainer();
        byte[] payload = data.get(storedCursor, PersistentDataType.BYTE_ARRAY);
        UUID uuid = player.getUniqueId();
        if (payload == null) {
            deferredCursors.remove(uuid);
            return false;
        }
        if (payload.length < 1 + Integer.BYTES || payload.length > OfflineInventoryStore.MAX_CURSOR_BYTES) {
            throw new IllegalArgumentException("待归还的光标物品无效");
        }
        ByteBuffer frame = ByteBuffer.wrap(payload);
        byte version = frame.get();
        int count = frame.getInt();
        if (version != 1 || count < 1 || count > OfflineInventoryStore.MAX_CURSOR_ITEMS) {
            throw new IllegalArgumentException("待归还的光标物品格式无效");
        }
        ItemStack[] items = ItemStack.deserializeItemsFromBytes(payload);
        if (Arrays.stream(items).anyMatch(item -> item == null || item.isEmpty())) {
            throw new IllegalArgumentException("待归还的光标物品无效");
        }
        long before = Arrays.stream(items).mapToLong(ItemStack::getAmount).sum();
        Map<Integer, ItemStack> remaining = player.getInventory().addItem(items);
        if (remaining.isEmpty()) {
            data.remove(storedCursor);
            deferredCursors.remove(uuid);
            return true;
        }
        deferredCursors.add(uuid);
        if (remaining.values().stream().mapToLong(ItemStack::getAmount).sum() == before) {
            return false;
        }
        ItemStack[] queued = remaining.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toArray(ItemStack[]::new);
        data.set(storedCursor, PersistentDataType.BYTE_ARRAY, ItemStack.serializeItemsAsBytes(queued));
        return true;
    }

    private void logRecoveryFailure(String action, UUID uuid, Throwable error) {
        plugin.getLogger().warning("[Reset] " + action + (uuid == null ? "" : " " + uuid) + " " + error.getMessage());
    }


    /**
     * debug resetplayer：先把玩家从对局中移除，再重置属性。
     */
    public void resetForCommand(Player player) {
        if (player == null) {
            return;
        }
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            GameRoom room = games.gameOf(player.getUniqueId());
            if (room != null) {
                room.debugRemovePlayer(player);
            }
            // debugRemovePlayer 会调度快照恢复；延迟一点再重置，确保恢复先执行。
            scheduler.runAtEntityLater(player, () -> {
                if (player.isOnline()) {
                    List<String> actions = resetNow(player);
                    player.sendMessage(plugin.messages().chat("debug.resetplayer.player"));
                    plugin.getLogger().info("[ResetPlayer] " + player.getName() + " " + String.join(", ", actions));
                }
            }, 2L);
        });
    }

    /**
     * 仅重置插件可能遗留的临时状态。必须在玩家实体线程调用。
     */
    public List<String> resetNow(Player player) {
        List<String> actions = new ArrayList<>();
        PacketEffects.clear(player);
        actions.add("清理失明/黑暗");
        PlayerWorldBorder.reset(player);
        actions.add("重置世界边界");

        boolean wasInvulnerable = player.isInvulnerable();
        if (wasInvulnerable) {
            player.setInvulnerable(false);
            actions.add("解除无敌");
        }
        if (!player.hasGravity()) {
            player.setGravity(true);
            actions.add("恢复重力");
        }
        player.setCanPickupItems(true);
        player.setFallDistance(0.0F);
        player.setFireTicks(0);

        resetAttribute(player, Attribute.MOVEMENT_SPEED, 0.1D);
        try {
            // Paper 的 setWalkSpeed 会除以 2 写入 abilities.walkingSpeed；默认内部值为 0.1。
            player.setWalkSpeed(0.2F);
        } catch (IllegalArgumentException ignored) {
        }
        resetAttribute(player, Attribute.JUMP_STRENGTH, 0.42D);

        // 对局会设置 invulnerable + ADVENTURE/SPECTATOR；只有这种“对局残留”才改回生存，
        // 避免影响正常以冒险/旁观模式进服的玩家。
        GameMode mode = player.getGameMode();
        if (wasInvulnerable && (mode == GameMode.ADVENTURE || mode == GameMode.SPECTATOR)) {
            player.setGameMode(GameMode.SURVIVAL);
            actions.add("恢复生存模式");
        }
        return actions;
    }

    private static void resetAttribute(Player player, Attribute attribute, double defaultValue) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        for (AttributeModifier modifier : new ArrayList<>(instance.getModifiers())) {
            instance.removeModifier(modifier);
        }
        instance.setBaseValue(defaultValue);
    }
}
