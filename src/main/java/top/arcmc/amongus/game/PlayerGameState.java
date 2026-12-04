package top.arcmc.amongus.game;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import top.arcmc.amongus.map.SpawnPoint;
import top.arcmc.amongus.role.Role;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单个玩家在一局中的状态。
 */
public final class PlayerGameState {

    private final UUID playerId;
    private volatile Role role;
    private final SpawnPoint entrance;
    private volatile PlayerSnapshot snapshot;
    private volatile CompletableFuture<Void> inventoryPersistence = CompletableFuture.completedFuture(null);

    private final AtomicBoolean dead = new AtomicBoolean(false);
    private final AtomicBoolean offline = new AtomicBoolean(false);
    private final AtomicBoolean entrySoundPlayed = new AtomicBoolean(false);

    // 阶段 6：玩家进入对局前的 TrChat 频道，用于结束后恢复。
    private volatile String originalChannel;
    // 对局内的唯一标识颜色（RGB），用于同皮肤玩家区分。
    private volatile int markerColor = -1;
    private volatile int emergencyMeetingsUsed;
    private long lastBoneReportHintAt;

    public PlayerGameState(UUID playerId, Role role, SpawnPoint entrance) {
        this.playerId = playerId;
        this.role = role;
        this.entrance = entrance;
    }

    public UUID playerId() {
        return playerId;
    }

    public Player player() {
        Player player = Bukkit.getPlayer(playerId);
        return player != null && player.isOnline() ? player : null;
    }

    public Role role() {
        return role;
    }

    public void setRole(Role value) {
        this.role = value;
    }

    public SpawnPoint entrance() {
        return entrance;
    }

    public PlayerSnapshot snapshot() {
        return snapshot;
    }

    public void setSnapshot(PlayerSnapshot snapshot) {
        this.snapshot = snapshot;
    }

    public CompletableFuture<Void> inventoryPersistence() {
        return inventoryPersistence;
    }

    public void setInventoryPersistence(CompletableFuture<Void> persistence) {
        inventoryPersistence = persistence;
    }

    public boolean isDead() {
        return dead.get();
    }

    public void setDead(boolean value) {
        dead.set(value);
    }

    public boolean isOffline() {
        return offline.get();
    }

    public void setOffline(boolean value) {
        offline.set(value);
    }

    boolean markEntrySoundPlayed() {
        return entrySoundPlayed.compareAndSet(false, true);
    }

    int emergencyMeetingsUsed() {
        return emergencyMeetingsUsed;
    }

    // 只在 GameRoom 的会议状态锁内更新。
    void recordEmergencyMeeting() {
        emergencyMeetingsUsed++;
    }

    // 同一次点击可能触发实体、位置和副手事件，最多每秒提示一次。
    synchronized boolean markBoneReportHint() {
        long now = System.nanoTime();
        if (lastBoneReportHintAt != 0 && now - lastBoneReportHintAt < 1_000_000_000L) {
            return false;
        }
        lastBoneReportHintAt = now;
        return true;
    }

    public String originalChannel() {
        return originalChannel;
    }

    public void setOriginalChannel(String value) {
        this.originalChannel = value;
    }

    public int markerColor() {
        return markerColor;
    }

    public void setMarkerColor(int value) {
        this.markerColor = value;
    }
}
