package top.arcmc.amongus.vent;

import top.arcmc.amongus.game.GameRoom;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 管道入口虚拟史莱姆 -> 管道点击目标。
 */
public final class VentClickRegistry {

    public record VentClick(UUID ownerId, GameRoom room, String ventId) {
    }

    private final Map<Integer, VentClick> byEntityId = new ConcurrentHashMap<>();

    public void register(int entityId, VentClick click) {
        byEntityId.put(entityId, click);
    }

    public void remove(int entityId) {
        byEntityId.remove(entityId);
    }

    public VentClick byEntityId(int entityId) {
        return byEntityId.get(entityId);
    }

    public void clearRoom(GameRoom room) {
        byEntityId.entrySet().removeIf(entry -> entry.getValue().room() == room);
    }

    public void clear() {
        byEntityId.clear();
    }
}
