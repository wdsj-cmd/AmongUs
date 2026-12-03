package top.arcmc.amongus.task;

import top.arcmc.amongus.game.GameRoom;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 虚拟 Interaction 实体 -> 任务点击目标。
 */
public final class TaskClickRegistry {

    public record TaskClick(UUID ownerId, GameRoom room, TaskManager manager,
                            AssignedTask task, TaskPoint point) {
    }

    private final Map<Integer, TaskClick> byEntityId = new ConcurrentHashMap<>();

    public void register(int entityId, TaskClick click) {
        byEntityId.put(entityId, click);
    }

    public void remove(int entityId) {
        byEntityId.remove(entityId);
    }

    public TaskClick byEntityId(int entityId) {
        return byEntityId.get(entityId);
    }

    public void clearRoom(GameRoom room) {
        byEntityId.entrySet().removeIf(entry -> entry.getValue().room() == room);
    }

    public void clear() {
        byEntityId.clear();
    }
}
