package top.arcmc.amongus.game;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 对局内玩家可见距离限制。
 *
 * 超过配置距离的存活玩家会被发包隐藏，避免小地图/雷达模组跨房间显示玩家位置。
 * 仅在 PLAYING 阶段生效；进入/离开会重新判定，边界带少量迟滞避免闪烁。
 */
public final class VisionController {
    private static final double IMPOSTOR_EXTRA_BLOCKS = 4.0D;

    private final GameRoom room;
    private final SchedulerAdapter scheduler;
    private final PlayerVisibility visibility;
    private final double hideDistanceSq;
    private final double impostorHideDistanceSq;
    private final Map<UUID, Set<UUID>> hiddenTargets = new ConcurrentHashMap<>();
    private volatile TaskHandle task;

    public VisionController(GameRoom room, SchedulerAdapter scheduler,
                            PlayerVisibility visibility, int distanceBlocks) {
        this.room = room;
        this.scheduler = scheduler;
        this.visibility = visibility;
        double distance = Math.max(0, distanceBlocks);
        this.hideDistanceSq = distance * distance;
        double impostorDistance = distance > 0 ? distance + IMPOSTOR_EXTRA_BLOCKS : 0;
        this.impostorHideDistanceSq = impostorDistance * impostorDistance;
    }

    public void start() {
        if (hideDistanceSq <= 0 || task != null) {
            return;
        }
        task = scheduler.runGlobalTimer(this::tick, 20L, 10L);
    }

    public void stop() {
        TaskHandle handle = task;
        task = null;
        if (handle != null) {
            handle.cancel();
        }
        hiddenTargets.clear();
    }

    /**
     * 查看者死亡：恢复它之前隐藏的存活玩家（旁观者可以看全部）。
     */
    public void onViewerDeath(Player viewer) {
        if (viewer == null) {
            return;
        }
        Set<UUID> current = hiddenTargets.remove(viewer.getUniqueId());
        if (current == null) {
            return;
        }
        for (UUID targetId : current) {
            Player target = Bukkit.getPlayer(targetId);
            if (target != null && target.isOnline() && !hiddenByActivity(targetId)) {
                visibility.show(target, List.of(viewer));
            }
        }
    }

    public void onViewerQuit(UUID viewerId) {
        if (viewerId != null) {
            hiddenTargets.remove(viewerId);
        }
    }

    /**
     * 目标死亡/掉线/进入管道：不再由本控制器管理，交给各自的可见性逻辑。
     */
    public void onTargetUnavailable(UUID targetId) {
        if (targetId == null) {
            return;
        }
        for (Set<UUID> targets : hiddenTargets.values()) {
            targets.remove(targetId);
        }
    }

    /** 新连接重新计算两个方向的可见性，保留死亡、管道和距离限制。 */
    public void onReconnect(Player returning, PlayerGameState returningState) {
        Location origin = returning.getLocation();
        for (PlayerGameState otherState : room.participantStates()) {
            if (otherState == returningState || otherState.isOffline()) {
                continue;
            }
            Player other = otherState.player();
            if (other == null) {
                continue;
            }
            scheduler.runAtEntity(other, () -> {
                if (!room.state().isRunning() || !returning.isOnline() || !other.isOnline()
                        || returningState.isOffline() || otherState.isOffline()
                        || room.participant(returningState.playerId()) != returningState
                        || room.participant(otherState.playerId()) != otherState) {
                    return;
                }
                Location target = other.getLocation();
                boolean sameWorld = origin.getWorld() != null && origin.getWorld().equals(target.getWorld());
                double distanceSq = sameWorld ? origin.distanceSquared(target) : Double.MAX_VALUE;
                syncReconnectedPair(returning, returningState, other, otherState, distanceSq);
                syncReconnectedPair(other, otherState, returning, returningState, distanceSq);
            });
        }
    }

    private void syncReconnectedPair(Player viewer, PlayerGameState viewerState, Player target,
                                     PlayerGameState targetState, double distanceSq) {
        UUID viewerId = viewerState.playerId();
        UUID targetId = targetState.playerId();
        boolean hiddenByActivity = hiddenByActivity(targetId);
        boolean hideByDistance = room.state() == GameState.PLAYING
                && !viewerState.isDead() && !targetState.isDead() && !hiddenByActivity
                && isDistanceHidden(viewerState.role().faction(), distanceSq, false);
        if (hideByDistance) {
            hiddenTargets.computeIfAbsent(viewerId, ignored -> ConcurrentHashMap.newKeySet()).add(targetId);
        } else {
            Set<UUID> hidden = hiddenTargets.get(viewerId);
            if (hidden != null) {
                hidden.remove(targetId);
            }
        }
        if (hideByDistance || hiddenByActivity || (targetState.isDead() && !viewerState.isDead())) {
            visibility.hideFrom(target, List.of(viewer));
        } else {
            visibility.show(target, List.of(viewer));
        }
    }

    /**
     * 会议开始：所有存活玩家互相可见（会议桌旁不应因距离限制隐身）。
     */
    public void onMeetingStart() {
        for (Map.Entry<UUID, Set<UUID>> entry : new ArrayList<>(hiddenTargets.entrySet())) {
            Player viewer = Bukkit.getPlayer(entry.getKey());
            if (viewer == null || !viewer.isOnline()) {
                continue;
            }
            for (UUID targetId : entry.getValue()) {
                Player target = Bukkit.getPlayer(targetId);
                if (target != null && target.isOnline()) {
                    visibility.show(target, List.of(viewer));
                }
            }
        }
        hiddenTargets.clear();
    }

    private boolean hiddenByActivity(UUID targetId) {
        return room.ventManager().isVenting(targetId) || room.cameraManager().isWatching(targetId);
    }

    private boolean isDistanceHidden(Faction viewer, double distanceSq, boolean wasHidden) {
        double limitSq = viewer == Faction.IMPOSTOR ? impostorHideDistanceSq : hideDistanceSq;
        // 目标已经隐藏时，进入视野距离的 90% 才恢复显示，避免边缘闪烁。
        return limitSq > 0 && distanceSq > (wasHidden ? limitSq * 0.81D : limitSq);
    }

    public boolean hasDistanceLimit() {
        return hideDistanceSq > 0;
    }

    public boolean allowsDistance(Faction viewer, double distanceSq) {
        return Double.isFinite(distanceSq) && !isDistanceHidden(viewer, distanceSq, false);
    }

    private void tick() {
        GameState current = room.state();
        if (current == GameState.MEETING) {
            // 会议期间不做距离隐藏，否则会议桌旁的人会互相看不见。
            onMeetingStart();
            return;
        }
        if (current != GameState.PLAYING) {
            return;
        }
        List<PlayerGameState> states = new ArrayList<>(room.participantStates());
        for (PlayerGameState viewerState : states) {
            Player viewer = viewerState.player();
            if (viewer == null || viewerState.isOffline()) {
                hiddenTargets.remove(viewerState.playerId());
                continue;
            }
            if (viewerState.isDead()) {
                onViewerDeath(viewer);
                continue;
            }
            UUID viewerId = viewerState.playerId();
            Faction viewerFaction = viewerState.role().faction();
            Set<UUID> hiddenSet = hiddenTargets.computeIfAbsent(viewerId, ignored -> ConcurrentHashMap.newKeySet());

            // 先清理已经不可用的目标（死亡/掉线/进管道），不主动 show，避免暴露。
            for (UUID targetId : new ArrayList<>(hiddenSet)) {
                PlayerGameState targetState = room.participant(targetId);
                if (targetState == null || targetState.isDead() || targetState.isOffline()
                        || hiddenByActivity(targetId)
                        || targetState.player() == null) {
                    hiddenSet.remove(targetId);
                }
            }

            for (PlayerGameState targetState : states) {
                UUID targetId = targetState.playerId();
                if (targetId.equals(viewerId) || targetState.isDead() || targetState.isOffline()
                        || hiddenByActivity(targetId)) {
                    continue;
                }
                Player target = targetState.player();
                if (target == null || !target.isOnline()) {
                    continue;
                }
                Location a = viewer.getLocation();
                Location b = target.getLocation();
                boolean sameWorld = a.getWorld() != null && a.getWorld().equals(b.getWorld());
                double distanceSq = sameWorld ? a.distanceSquared(b) : Double.MAX_VALUE;

                if (isDistanceHidden(viewerFaction, distanceSq, hiddenSet.contains(targetId))) {
                    if (hiddenSet.add(targetId)) {
                        visibility.hideFrom(target, List.of(viewer));
                    }
                } else if (hiddenSet.remove(targetId)) {
                    visibility.show(target, List.of(viewer));
                }
            }
        }
    }
}
