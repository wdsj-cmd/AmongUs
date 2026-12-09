package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.util.Heads;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 尸体（发包玩家头颅 + Interaction 点击判定）。
 */
public final class CorpseManager {
    private static final float HITBOX_WIDTH = 1.0F;
    private static final float HITBOX_HEIGHT = 1.0F;
    private static final float HEAD_SCALE = 1.6F;
    private static final double HEAD_LIFT = 0.2D;

    public record Corpse(GameRoom room,
                         UUID ownerId,
                         String ownerName,
                         VirtualEntity display,
                         VirtualEntity interaction,
                         VirtualEntity label,
                         Location location) {
        public Corpse(GameRoom room, UUID ownerId, String ownerName, VirtualEntity display,
                      VirtualEntity interaction, Location location) {
            this(room, ownerId, ownerName, display, interaction, display, location);
        }
    }

    private final VirtualEntityManager entities;
    private final Map<Integer, Corpse> byInteraction = new ConcurrentHashMap<>();
    private final Map<GameRoom, Set<Corpse>> byRoom = new ConcurrentHashMap<>();

    public CorpseManager(VirtualEntityManager entities) {
        this.entities = entities;
    }

    public Corpse spawnCorpse(GameRoom room, Player dead) {
        return spawnCorpse(room, dead, dead.getLocation());
    }

    public Corpse spawnCorpse(GameRoom room, Player dead, Location origin) {
        return spawnCorpse(room, dead, origin, false);
    }

    public Corpse spawnCorpse(GameRoom room, Player dead, Location origin, boolean highlighted) {
        ItemStack head = Heads.corpseHead(dead);
        Location location = origin.clone().add(0.0D, 0.2D, 0.0D);

        List<EntityData<?>> displayData = new ArrayList<>(List.of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) (highlighted ? 0x40 : 0)),
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(HEAD_SCALE, HEAD_SCALE, HEAD_SCALE)),
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(23, EntityDataTypes.ITEMSTACK, SpigotConversionUtil.fromBukkitItemStack(head))
        ));
        if (highlighted) {
            displayData.add(new EntityData<>(17, EntityDataTypes.FLOAT, 16.0F)); // Display view range
            displayData.add(new EntityData<>(22, EntityDataTypes.INT, 0xFF0000)); // Glow color override
        }
        List<EntityData<?>> interactionData = List.<EntityData<?>>of(
                new EntityData<>(8, EntityDataTypes.FLOAT, HITBOX_WIDTH),
                new EntityData<>(9, EntityDataTypes.FLOAT, HITBOX_HEIGHT),
                new EntityData<>(10, EntityDataTypes.BOOLEAN, true)
        );

        Location headLocation = location.clone().add(0.0D, HEAD_LIFT, 0.0D);
        VirtualEntity display = entities.create(EntityTypes.ITEM_DISPLAY, headLocation, displayData);
        VirtualEntity interaction = entities.create(EntityTypes.INTERACTION, location, interactionData);
        PlayerGameState owner = room.participant(dead.getUniqueId());
        var text = net.kyori.adventure.text.Component.text(dead.getName())
                .append(net.kyori.adventure.text.Component.newline())
                .append(top.arcmc.amongus.util.PlayerColors.label(owner == null ? -1 : owner.markerColor()));
        VirtualEntity label = entities.create(EntityTypes.TEXT_DISPLAY, location.clone().add(0, 1.05D, 0), List.of(
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, text),
                new EntityData<>(25, EntityDataTypes.INT, 0),
                new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1)));
        Corpse corpse = new Corpse(room, dead.getUniqueId(), dead.getName(),
                display, interaction, label, location);

        byInteraction.put(interaction.entityId(), corpse);
        byRoom.computeIfAbsent(room, ignored -> ConcurrentHashMap.newKeySet()).add(corpse);
        for (PlayerGameState state : room.participantStates()) {
            Player viewer = state.player();
            if (viewer == null) {
                continue;
            }
            display.spawnFor(viewer);
            interaction.spawnFor(viewer);
            label.spawnFor(viewer);
        }

        return corpse;
    }

    public Corpse byInteraction(int entityId) {
        return byInteraction.get(entityId);
    }

    /** Resolves the corpse independently of the other entity selected by the client. */
    public Corpse targetedCorpse(GameRoom room, Player player) {
        Set<Corpse> corpses = byRoom.get(room);
        if (corpses == null || corpses.isEmpty()) {
            return null;
        }
        Location eye = player.getEyeLocation();
        var world = eye.getWorld();
        if (world == null) {
            return null;
        }
        var start = eye.toVector();
        var direction = eye.getDirection();
        var range = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = range == null ? 3.0D : range.getValue();
        UUID viewer = player.getUniqueId();
        double nearestDistance = reach;
        Corpse nearest = null;
        double half = HITBOX_WIDTH / 2.0D;
        for (Corpse corpse : corpses) {
            Location at = corpse.location();
            if (at.getWorld() != world || !corpse.interaction().viewers().contains(viewer)) {
                continue;
            }
            BoundingBox box = new BoundingBox(at.getX() - half, at.getY(), at.getZ() - half,
                    at.getX() + half, at.getY() + HITBOX_HEIGHT, at.getZ() + half);
            var hit = box.rayTrace(start, direction, nearestDistance);
            if (hit != null) {
                nearestDistance = hit.getHitPosition().distance(start);
                nearest = corpse;
            }
        }
        if (nearest == null || room.sabotage().blocksDoorSight(start, direction, nearestDistance)) {
            return null;
        }
        var wall = world.rayTraceBlocks(eye, direction, nearestDistance, FluidCollisionMode.NEVER, true);
        return wall == null ? nearest : null;
    }

    public void showTo(GameRoom room, Player viewer) {
        Set<Corpse> corpses = byRoom.get(room);
        if (corpses == null) {
            return;
        }
        for (Corpse corpse : corpses) {
            corpse.display().spawnFor(viewer);
            corpse.interaction().spawnFor(viewer);
            corpse.label().spawnFor(viewer);
        }
    }

    public void forgetViewer(GameRoom room, UUID playerId) {
        for (Corpse corpse : corpsesOf(room)) {
            corpse.display().viewers().remove(playerId);
            corpse.interaction().viewers().remove(playerId);
            corpse.label().viewers().remove(playerId);
        }
    }

    public void remove(Corpse corpse) {
        if (corpse == null) {
            return;
        }
        byInteraction.remove(corpse.interaction().entityId());
        Set<Corpse> set = byRoom.get(corpse.room());
        if (set != null) {
            set.remove(corpse);
            if (set.isEmpty()) {
                byRoom.remove(corpse.room());
            }
        }
        entities.destroy(corpse.display());
        entities.destroy(corpse.interaction());
        entities.destroy(corpse.label());
    }

    public void destroyAll(GameRoom room) {
        Set<Corpse> set = byRoom.remove(room);
        if (set == null) {
            return;
        }
        for (Corpse corpse : new ArrayList<>(set)) {
            byInteraction.remove(corpse.interaction().entityId());
            entities.destroy(corpse.display());
            entities.destroy(corpse.interaction());
            entities.destroy(corpse.label());
        }
    }

    public int count(GameRoom room) {
        Set<Corpse> set = byRoom.get(room);
        return set == null ? 0 : set.size();
    }

    /**
     * 当前地图上仍存在的尸体快照。
     *
     * 主动会议开始前用它统计未报告的尸体，销毁后再也查不到，所以必须在清理前调用。
     */
    public List<Corpse> corpsesOf(GameRoom room) {
        Set<Corpse> set = byRoom.get(room);
        return set == null ? List.of() : new ArrayList<>(set);
    }

    public void clearAll() {
        for (Corpse corpse : new ArrayList<>(byInteraction.values())) {
            entities.destroy(corpse.display());
            entities.destroy(corpse.interaction());
            entities.destroy(corpse.label());
        }
        byInteraction.clear();
        byRoom.clear();
    }
}
