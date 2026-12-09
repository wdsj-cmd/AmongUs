package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.vector.positionpath.SteppedPositionPath;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCollectItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDamageEvent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMovement;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntitySoundEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHurtAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWaypoint;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.VisionController;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.util.Keys;

import java.util.Arrays;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps out-of-range player updates off the connection of a living participant. */
public final class EntityRangeGuard implements Listener {
    private static final int MAX_RESYNCS_PER_REFRESH = 2;
    private static final long RESYNC_RETRY_MILLIS = 1000L;
    private record Context(GameRoom room, Faction faction, Location origin) {}

    private static final class View {
        final Map<Integer, Entity> tracked = new ConcurrentHashMap<>();
        final Set<Integer> playerEntities = ConcurrentHashMap.newKeySet();
        final Map<Integer, Vector3d> positions = new ConcurrentHashMap<>();
        final Set<Integer> known = ConcurrentHashMap.newKeySet();
        final Set<Integer> suppressed = ConcurrentHashMap.newKeySet();
        final Map<Integer, Entity> resyncing = new ConcurrentHashMap<>();
        final Map<Integer, Long> retryAfter = new ConcurrentHashMap<>();
        private volatile GameRoom limitedRoom;

        synchronized void updateRoom(Context context) {
            GameRoom room = context == null ? null : context.room();
            if (limitedRoom != room) {
                positions.clear();
                limitedRoom = room;
            }
        }
    }

    private final Plugin plugin;
    private final GameManager games;
    private final SchedulerAdapter scheduler;
    private final Map<UUID, View> views = new ConcurrentHashMap<>();

    public EntityRangeGuard(Plugin plugin, GameManager games, SchedulerAdapter scheduler) {
        this.plugin = plugin;
        this.games = games;
        this.scheduler = scheduler;
        scheduler.runGlobalTimer(this::refreshViewers, 2L, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTrack(PlayerTrackEntityEvent event) {
        Entity target = event.getEntity();
        if (!(target instanceof Player) && !(target instanceof Mannequin
                && target.getPersistentDataContainer().has(Keys.CAMERA_BODY_ROOM, PersistentDataType.STRING))) {
            return;
        }
        View view = views.computeIfAbsent(event.getPlayer().getUniqueId(), ignored -> new View());
        int id = target.getEntityId();
        view.playerEntities.add(id);
        if (!event.isCancelled()) {
            view.tracked.put(id, target);
        } else if (view.resyncing.get(id) == target) {
            view.tracked.remove(id, target);
            view.positions.remove(id);
            view.retryAfter.remove(id);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUntrack(PlayerUntrackEntityEvent event) {
        View view = views.get(event.getPlayer().getUniqueId());
        int id = event.getEntity().getEntityId();
        // Native pairing can synchronously untrack and retrack the entity being refreshed.
        if (view != null && view.resyncing.get(id) == event.getEntity()) {
            return;
        }
        if (view != null && view.tracked.remove(id, event.getEntity())) {
            view.positions.remove(id);
            view.suppressed.remove(id);
            view.retryAfter.remove(id);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        views.remove(event.getPlayer().getUniqueId());
    }

    private Context activeContext(Player viewer) {
        GameRoom room = games.gameOf(viewer.getUniqueId());
        if (room == null || !room.visionController().hasDistanceLimit()) {
            return null;
        }
        GameState phase = room.state();
        var state = room.participant(viewer.getUniqueId());
        if (!phase.isLocked() || state == null || state.isDead() || state.isOffline()) {
            return null;
        }
        return new Context(room, state.role().faction(), viewer.getLocation());
    }

    void filter(PacketSendEvent event) {
        if (event.isCancelled() || !(event.getPacketType() instanceof PacketType.Play.Server type)) {
            return;
        }
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        Player viewer = event.getPlayer();
        if (viewer == null) {
            viewer = Bukkit.getPlayer(user.getUUID());
        }
        if (viewer == null) {
            return;
        }
        View view = views.get(user.getUUID());
        Context context = activeContext(viewer);
        if (context == null && (view == null || view.suppressed.isEmpty() && view.limitedRoom == null)
                && type != PacketType.Play.Server.SPAWN_ENTITY
                && type != PacketType.Play.Server.DESTROY_ENTITIES
                && type != PacketType.Play.Server.RESPAWN) {
            return;
        }
        if (view == null) {
            view = views.computeIfAbsent(user.getUUID(), ignored -> new View());
        }
        view.updateRoom(context);
        try {
            if (!allowPacket(event, type, viewer, view, context, user)) {
                event.setCancelled(true);
            }
        } catch (RuntimeException error) {
            event.setCancelled(true);
            plugin.getLogger().fine(() -> "[Vision] 无法检查实体数据包 " + type + ": " + error.getMessage());
        }
    }

    private boolean allowPacket(PacketSendEvent event, PacketType.Play.Server type, Player viewer, View view,
                                Context context, User user) {
        switch (type) {
            case SPAWN_ENTITY -> {
                var packet = new WrapperPlayServerSpawnEntity(event);
                int id = packet.getEntityId();
                if (EntityTypes.PLAYER.equals(packet.getEntityType())) {
                    view.playerEntities.add(id);
                }
                return allowEntity(viewer, view, context, user, id, packet.getPosition(), true);
            }
            case ENTITY_POSITION_SYNC -> {
                var packet = new WrapperPlayServerEntityPositionSync(event);
                int id = packet.getId();
                if (!view.playerEntities.contains(id) || id == viewer.getEntityId()) {
                    return true;
                }
                var path = packet.getPosition();
                if (context != null && path instanceof SteppedPositionPath stepped) {
                    for (var step : stepped.getSteps()) {
                        if (!allowsPosition(context.room().visionController(), context.faction(), context.origin(), step.position())) {
                            suppress(view, user, id);
                            return false;
                        }
                    }
                }
                return allowMove(viewer, view, context, user, id, path.getEndPosition());
            }
            case ENTITY_TELEPORT -> {
                var packet = new WrapperPlayServerEntityTeleport(event);
                int id = packet.getEntityId();
                var destination = resolvePosition(view.positions.get(id), packet.getPosition(),
                        packet.getRelativeFlags().getFullMask() & 7, false);
                return allowMove(viewer, view, context, user, id, destination);
            }
            case ENTITY_RELATIVE_MOVE -> {
                var packet = new WrapperPlayServerEntityRelativeMove(event);
                int id = packet.getEntityId();
                var delta = new Vector3d(packet.getDeltaX(), packet.getDeltaY(), packet.getDeltaZ());
                return allowMove(viewer, view, context, user, id, resolvePosition(view.positions.get(id), delta, 7, true));
            }
            case ENTITY_RELATIVE_MOVE_AND_ROTATION -> {
                var packet = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
                int id = packet.getEntityId();
                var delta = new Vector3d(packet.getDeltaX(), packet.getDeltaY(), packet.getDeltaZ());
                return allowMove(viewer, view, context, user, id, resolvePosition(view.positions.get(id), delta, 7, true));
            }
            case SET_PASSENGERS -> {
                var packet = new WrapperPlayServerSetPassengers(event);
                return allowReference(viewer, view, context, user, packet.getEntityId())
                        && Arrays.stream(packet.getPassengers()).allMatch(id -> allowReference(viewer, view, context, user, id));
            }
            case ATTACH_ENTITY -> {
                var packet = new WrapperPlayServerAttachEntity(event);
                return allowReference(viewer, view, context, user, packet.getAttachedId())
                        && allowReference(viewer, view, context, user, packet.getHoldingId());
            }
            case COLLECT_ITEM -> {
                var packet = new WrapperPlayServerCollectItem(event);
                return allowReference(viewer, view, context, user, packet.getCollectedEntityId())
                        && allowReference(viewer, view, context, user, packet.getCollectorEntityId());
            }
            case DAMAGE_EVENT -> {
                var packet = new WrapperPlayServerDamageEvent(event);
                return allowReference(viewer, view, context, user, packet.getEntityId())
                        && allowReference(viewer, view, context, user, packet.getSourceCauseId())
                        && allowReference(viewer, view, context, user, packet.getSourceDirectId());
            }
            case DESTROY_ENTITIES -> {
                var packet = new WrapperPlayServerDestroyEntities(event);
                int[] entities = packet.getEntityIds();
                int[] visible = new int[entities.length];
                int retained = 0;
                for (int id : entities) {
                    view.positions.remove(id);
                    boolean known = view.known.remove(id);
                    if (context == null || known || !view.playerEntities.contains(id)) {
                        visible[retained++] = id;
                    }
                }
                if (retained != entities.length) {
                    if (retained == 0) {
                        return false;
                    }
                    packet.setEntityIds(Arrays.copyOf(visible, retained));
                    event.markForReEncode(true);
                }
                return true;
            }
            case RESPAWN -> {
                view.known.clear();
                view.positions.clear();
                view.suppressed.clear();
                view.retryAfter.clear();
                return true;
            }
            case DEBUG_ENTITY_VALUE -> {
                return context == null;
            }
            case WAYPOINT -> {
                if (context == null) {
                    return true;
                }
                var packet = new WrapperPlayServerWaypoint(event);
                return packet.getOperation() == WrapperPlayServerWaypoint.Operation.UNTRACK
                        || packet.getWaypoint().getIdentifier().isRight();
            }
            default -> {
                int id = switch (type) {
                    case ENTITY_MOVEMENT -> new WrapperPlayServerEntityMovement(event).getEntityId();
                    case ENTITY_ROTATION -> new WrapperPlayServerEntityRotation(event).getEntityId();
                    case ENTITY_HEAD_LOOK -> new WrapperPlayServerEntityHeadLook(event).getEntityId();
                    case ENTITY_VELOCITY -> new WrapperPlayServerEntityVelocity(event).getEntityId();
                    case ENTITY_METADATA -> new WrapperPlayServerEntityMetadata(event).getEntityId();
                    case ENTITY_EQUIPMENT -> new WrapperPlayServerEntityEquipment(event).getEntityId();
                    case ENTITY_ANIMATION -> new WrapperPlayServerEntityAnimation(event).getEntityId();
                    case ENTITY_STATUS -> new WrapperPlayServerEntityStatus(event).getEntityId();
                    case ENTITY_EFFECT -> new WrapperPlayServerEntityEffect(event).getEntityId();
                    case REMOVE_ENTITY_EFFECT -> new WrapperPlayServerRemoveEntityEffect(event).getEntityId();
                    case ENTITY_SOUND_EFFECT -> new WrapperPlayServerEntitySoundEffect(event).getEntityId();
                    case UPDATE_ATTRIBUTES -> new WrapperPlayServerUpdateAttributes(event).getEntityId();
                    case HURT_ANIMATION -> new WrapperPlayServerHurtAnimation(event).getEntityId();
                    default -> 0;
                };
                return allowReference(viewer, view, context, user, id);
            }
        }
    }

    private boolean allowReference(Player viewer, View view, Context context, User user, int id) {
        return id <= 0 || allowEntity(viewer, view, context, user, id, null, false);
    }

    private boolean allowMove(Player viewer, View view, Context context, User user, int id, Vector3d destination) {
        if (context != null && id != viewer.getEntityId() && view.playerEntities.contains(id) && destination == null) {
            suppress(view, user, id);
            return false;
        }
        return allowEntity(viewer, view, context, user, id, destination, false);
    }

    private boolean allowEntity(Player viewer, View view, Context context, User user, int id,
                                Vector3d position, boolean spawn) {
        if (id == viewer.getEntityId() || !view.playerEntities.contains(id)) {
            return true;
        }
        if (context != null) {
            if ((!spawn && !view.positions.containsKey(id)) || !allowedTarget(view, context, id)
                    || (position != null && !allowsPosition(context.room().visionController(),
                            context.faction(), context.origin(), position))) {
                suppress(view, user, id);
                return false;
            }
        }
        if (spawn) {
            view.suppressed.remove(id);
            view.known.add(id);
            view.retryAfter.remove(id);
        } else if (view.suppressed.contains(id)) {
            return false;
        }
        if (context != null && position != null) {
            view.positions.put(id, position);
        }
        return true;
    }

    private boolean allowedTarget(View view, Context context, int id) {
        Entity target = view.tracked.get(id);
        if (target == null) {
            return false;
        }
        if (target instanceof Player player) {
            UUID targetId = player.getUniqueId();
            var targetState = context.room().participant(targetId);
            if (targetState == null || targetState.isDead() || targetState.isOffline()
                    || context.room().ventManager().isVenting(targetId)
                    || context.room().cameraManager().isWatching(targetId)) {
                return false;
            }
        }
        return allowsTargetLocation(context, target.getLocation());
    }

    private static boolean allowsTargetLocation(Context context, Location target) {
        return (target.getWorld() == null || target.getWorld() == context.origin().getWorld())
                && allowsPosition(context.room().visionController(), context.faction(), context.origin(),
                new Vector3d(target.getX(), target.getY(), target.getZ()));
    }

    static boolean allowsPosition(VisionController vision, Faction faction, Location origin, Vector3d target) {
        double x = target.getX() - origin.getX();
        double y = target.getY() - origin.getY();
        double z = target.getZ() - origin.getZ();
        return vision.allowsDistance(faction, x * x + y * y + z * z);
    }

    static Vector3d resolvePosition(Vector3d base, Vector3d value, int relativeAxes, boolean quantize) {
        if (relativeAxes == 0) {
            return value;
        }
        if (base == null) {
            return null;
        }
        return new Vector3d(
                (relativeAxes & 1) == 0 ? value.getX() : applyDelta(base.getX(), value.getX(), quantize),
                (relativeAxes & 2) == 0 ? value.getY() : applyDelta(base.getY(), value.getY(), quantize),
                (relativeAxes & 4) == 0 ? value.getZ() : applyDelta(base.getZ(), value.getZ(), quantize));
    }

    private static double applyDelta(double base, double delta, boolean quantize) {
        if (quantize && delta != 0) {
            return (Math.round(base * 4096) + Math.round(delta * 4096)) / 4096.0D;
        }
        return base + delta;
    }

    private static void suppress(View view, User user, int id) {
        view.positions.remove(id);
        view.suppressed.add(id);
        if (view.known.remove(id)) {
            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(id));
        }
    }

    private void refreshViewers() {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            View view = views.get(viewer.getUniqueId());
            if (games.gameOf(viewer.getUniqueId()) != null || view != null && !view.suppressed.isEmpty()) {
                scheduler.runAtEntity(viewer, () -> refreshViewer(viewer));
            }
        }
    }

    private void refreshViewer(Player viewer) {
        User user = PacketSender.userOf(viewer);
        if (user == null) {
            return;
        }
        Context context = activeContext(viewer);
        View view = views.computeIfAbsent(viewer.getUniqueId(), ignored -> new View());
        view.updateRoom(context);
        if (context == null && view.suppressed.isEmpty()) {
            return;
        }
        int refreshed = 0;
        long now = System.currentTimeMillis();
        // hide/show modifies tracking synchronously. Iterating the live map can revisit reinserted entries forever.
        for (Entity target : List.copyOf(view.tracked.values())) {
            int id = target.getEntityId();
            if (id == viewer.getEntityId() || !target.isValid() || view.tracked.get(id) != target) {
                continue;
            }
            if (recheck(view, context, user, id) && viewer.canSee(target)
                    && refreshed < MAX_RESYNCS_PER_REFRESH && now >= view.retryAfter.getOrDefault(id, 0L)
                    && view.tracked.get(id) == target && view.resyncing.putIfAbsent(id, target) == null) {
                refreshed++;
                view.retryAfter.put(id, now + RESYNC_RETRY_MILLIS);
                try {
                    // Keep a valid mapping while native pairing rebuilds the client's movement baseline.
                    viewer.hideEntity(plugin, target);
                    viewer.showEntity(plugin, target);
                } finally {
                    view.resyncing.remove(id, target);
                }
            }
        }
        view.suppressed.removeIf(id -> !view.tracked.containsKey(id));
    }

    private boolean recheck(View view, Context context, User user, int id) {
        if (context == null) {
            return view.suppressed.contains(id);
        }
        if (!allowedTarget(view, context, id)) {
            suppress(view, user, id);
            return false;
        }
        if (view.positions.containsKey(id)) {
            return false;
        }
        suppress(view, user, id);
        return true;
    }
}
