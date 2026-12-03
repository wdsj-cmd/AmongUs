package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import org.bukkit.Location;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 虚拟实体 ID 分配与统一清理。
 *
 * ID 从 15 亿开始，避开正常实体 ID。
 */
public final class VirtualEntityManager {

    private final AtomicInteger nextEntityId = new AtomicInteger(1_500_000_000);
    private final List<VirtualEntity> entities = new ArrayList<>();

    public synchronized VirtualEntity create(EntityType type, Location location, List<EntityData<?>> metadata) {
        VirtualEntity entity = new VirtualEntity(nextEntityId.getAndIncrement(), type, location, metadata);
        entities.add(entity);
        return entity;
    }

    public synchronized void destroy(VirtualEntity entity) {
        if (entity == null) {
            return;
        }
        entity.destroyForAll();
        entities.remove(entity);
    }

    public synchronized void destroyAll() {
        for (VirtualEntity entity : new ArrayList<>(entities)) {
            entity.destroyForAll();
        }
        entities.clear();
    }

    public synchronized int count() {
        return entities.size();
    }
}
