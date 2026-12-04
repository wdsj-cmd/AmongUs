package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 纯发包虚拟实体。
 *
 * 每个查看者都会收到同一 entityId 的 spawn + metadata；
 * 服务端没有对应实体，因此不会污染世界。
 */
public final class VirtualEntity {

    private final int entityId;
    private final UUID uuid = UUID.randomUUID();
    private final EntityType type;
    private final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
    private volatile Location location;
    private volatile List<EntityData<?>> metadata;
    private volatile boolean destroyed;

    VirtualEntity(int entityId, EntityType type, Location location, List<EntityData<?>> metadata) {
        this.entityId = entityId;
        this.type = type;
        this.location = location.clone();
        this.metadata = List.copyOf(metadata);
    }

    public int entityId() {
        return entityId;
    }

    public EntityType type() {
        return type;
    }

    public Location location() {
        return location.clone();
    }

    public Set<UUID> viewers() {
        return viewers;
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    public void spawnFor(Player viewer) {
        if (destroyed || viewer == null || !viewer.isConnected()) {
            return;
        }
        if (!viewers.add(viewer.getUniqueId())) {
            return;
        }
        Location loc = location;
        PacketSender.send(viewer, new WrapperPlayServerSpawnEntity(
                entityId,
                Optional.of(uuid),
                type,
                new Vector3d(loc.getX(), loc.getY(), loc.getZ()),
                loc.getPitch(),
                loc.getYaw(),
                loc.getYaw(),
                0,
                Optional.empty()
        ));
        PacketSender.send(viewer, new WrapperPlayServerEntityMetadata(entityId, metadata));
    }

    public void destroyFor(Player viewer) {
        if (viewer == null) {
            return;
        }
        if (viewers.remove(viewer.getUniqueId())) {
            PacketSender.send(viewer, new WrapperPlayServerDestroyEntities(entityId));
        }
    }

    public void destroyForAll() {
        destroyed = true;
        for (UUID viewerId : List.copyOf(viewers)) {
            Player viewer = org.bukkit.Bukkit.getPlayer(viewerId);
            if (viewer != null && viewer.isOnline()) {
                PacketSender.send(viewer, new WrapperPlayServerDestroyEntities(entityId));
            }
        }
        viewers.clear();
    }

    public void updateMetadata(List<EntityData<?>> newMetadata) {
        this.metadata = List.copyOf(newMetadata);
        for (UUID viewerId : List.copyOf(viewers)) {
            Player viewer = org.bukkit.Bukkit.getPlayer(viewerId);
            if (viewer != null && viewer.isOnline()) {
                PacketSender.send(viewer, new WrapperPlayServerEntityMetadata(entityId, metadata));
            }
        }
    }

    public void teleportForAll(Location destination) {
        this.location = destination.clone();
        for (UUID viewerId : List.copyOf(viewers)) {
            Player viewer = org.bukkit.Bukkit.getPlayer(viewerId);
            if (viewer != null && viewer.isOnline()) {
                PacketSender.send(viewer, new WrapperPlayServerEntityTeleport(
                        entityId,
                        new Vector3d(destination.getX(), destination.getY(), destination.getZ()),
                        0.0F,
                        0.0F,
                        false
                ));
            }
        }
    }

    /** Move only for an authorized viewer, retaining the latest spawn location for new viewers. */
    public void teleportFor(Player viewer, Location destination) {
        if (destroyed || viewer == null) {
            return;
        }
        this.location = destination.clone();
        if (viewers.contains(viewer.getUniqueId())) {
            PacketSender.send(viewer, new WrapperPlayServerEntityTeleport(
                    entityId,
                    new Vector3d(destination.getX(), destination.getY(), destination.getZ()),
                    0.0F, 0.0F, false));
        }
    }
}
