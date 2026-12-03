package top.arcmc.amongus.game;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import top.arcmc.amongus.packet.PacketSender;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 只向准备击杀的伪装者发送目标轮廓。 */
public final class KillPreview {

    private static final int SHARED_FLAGS = 0;
    private static final int GLOWING = 0x40;

    private record Outline(Entity target, int entityId) {}

    private static final class TargetCheck {
        private final Entity target;

        private TargetCheck(Entity target) {
            this.target = target;
        }
    }

    private final GameRoom room;
    private final SchedulerAdapter scheduler;
    private final Map<UUID, Outline> outlines = new ConcurrentHashMap<>();
    private final Map<UUID, TargetCheck> pending = new ConcurrentHashMap<>();
    private volatile TaskHandle task;

    KillPreview(GameRoom room, SchedulerAdapter scheduler) {
        this.room = room;
        this.scheduler = scheduler;
    }

    void start() {
        if (task == null) {
            task = scheduler.runGlobalTimer(this::tick, 1L, 3L);
        }
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        clearOutlines();
    }

    public boolean hasOutline(UUID viewerId) {
        return outlines.containsKey(viewerId);
    }

    void forget(UUID viewerId) {
        pending.remove(viewerId);
        outlines.remove(viewerId);
    }

    void clearOutlines() {
        pending.clear();
        for (UUID id : outlines.keySet()) {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer == null || !viewer.isOnline()) {
                forget(id);
            } else {
                onEntityThread(viewer, () -> clear(viewer));
            }
        }
    }

    private void tick() {
        if (room.state() != GameState.PLAYING) {
            clearOutlines();
            return;
        }
        for (PlayerGameState state : room.participantStates()) {
            if (state.role().faction() == Faction.IMPOSTOR || hasOutline(state.playerId())) {
                Player viewer = state.player();
                if (viewer != null) {
                    scheduler.runAtEntity(viewer, () -> update(viewer));
                }
            }
        }
    }

    private void update(Player viewer) {
        UUID id = viewer.getUniqueId();
        Entity target = room.killPreviewTarget(viewer);
        if (target == null) {
            clear(viewer);
            return;
        }
        Outline previous = outlines.get(id);
        if (previous != null && previous.target() != target) {
            clear(viewer);
        }
        if (scheduler.isOwnedByCurrentRegion(target)) {
            pending.remove(id);
            inspectTarget(viewer, target, null);
            return;
        }
        TargetCheck current = pending.get(id);
        if (current == null || current.target != target) {
            TargetCheck check = new TargetCheck(target);
            pending.put(id, check);
            scheduler.runAtEntity(target, () -> inspectTarget(viewer, target, check));
        }
    }

    private void inspectTarget(Player viewer, Entity target, TargetCheck check) {
        UUID viewerId = viewer.getUniqueId();
        if (check != null && pending.get(viewerId) != check) {
            return;
        }
        // Folia 要在目标所在区域读取实体追踪和元数据。
        boolean tracked = target.getTrackedBy().contains(viewer);
        Outline current = outlines.get(viewerId);
        Byte flags = tracked && (current == null || current.target() != target) ? readFlags(target) : null;
        int entityId = target.getEntityId();
        onEntityThread(viewer, () -> {
            if (check != null && (!pending.remove(viewerId, check) || room.killPreviewTarget(viewer) != target)) {
                return;
            }
            if (!tracked) {
                outlines.computeIfPresent(viewerId, (ignored, outline) -> outline.target() == target ? null : outline);
            } else if (flags != null && room.state() == GameState.PLAYING) {
                outlines.put(viewerId, new Outline(target, entityId));
                sendFlags(viewer, entityId, outlineFlags(flags));
            }
        });
    }

    void clear(Player viewer) {
        UUID viewerId = viewer.getUniqueId();
        pending.remove(viewerId);
        Outline previous = outlines.remove(viewerId);
        if (previous == null) {
            return;
        }
        onEntityThread(previous.target(), () -> {
            if (previous.target().getTrackedBy().contains(viewer)) {
                byte flags = readFlags(previous.target());
                onEntityThread(viewer, () -> {
                    Outline current = outlines.get(viewerId);
                    if (current == null || current.entityId() != previous.entityId()) {
                        sendFlags(viewer, previous.entityId(), flags);
                    }
                });
            }
        });
    }

    private void onEntityThread(Entity entity, Runnable action) {
        if (scheduler.isOwnedByCurrentRegion(entity)) {
            action.run();
        } else {
            scheduler.runAtEntity(entity, action);
        }
    }

    // 原版的蹲下、燃烧等动作也会更新此字节，保持发给当前查看者的轮廓。
    public boolean applyOutline(UUID viewerId, WrapperPlayServerEntityMetadata packet) {
        Outline outline = outlines.get(viewerId);
        if (outline == null || outline.entityId() != packet.getEntityId()) {
            return false;
        }
        List<EntityData<?>> metadata = packet.getEntityMetadata();
        for (int i = 0; i < metadata.size(); i++) {
            EntityData<?> entry = metadata.get(i);
            if (entry.getIndex() == SHARED_FLAGS && entry.getValue() instanceof Byte flags) {
                byte glowing = outlineFlags(flags);
                if (glowing == flags) {
                    return false;
                }
                List<EntityData<?>> updated = new ArrayList<>(metadata);
                updated.set(i, new EntityData<>(SHARED_FLAGS, EntityDataTypes.BYTE, glowing));
                packet.setEntityMetadata(updated);
                return true;
            }
        }
        return false;
    }

    private static byte readFlags(Entity target) {
        for (EntityData<?> entry : SpigotConversionUtil.getEntityMetadata(target)) {
            if (entry.getIndex() == SHARED_FLAGS && entry.getValue() instanceof Byte flags) {
                return flags;
            }
        }
        return 0;
    }

    private static byte outlineFlags(byte flags) {
        return (byte) (flags | GLOWING);
    }

    private static void sendFlags(Player viewer, int entityId, byte flags) {
        PacketSender.send(viewer, new WrapperPlayServerEntityMetadata(entityId,
                List.of(new EntityData<>(SHARED_FLAGS, EntityDataTypes.BYTE, flags))));
    }
}
