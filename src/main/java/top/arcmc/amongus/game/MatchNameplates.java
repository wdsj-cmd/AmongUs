package top.arcmc.amongus.game;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import net.kyori.adventure.text.Component;
import top.arcmc.amongus.util.PlayerColors;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import top.arcmc.amongus.packet.VirtualEntity;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/** Match-only names rendered with depth testing, while NametagHider hides vanilla names. */
public final class MatchNameplates {
    private record Frame(Player player, PlayerGameState state, Location feet, Location head,
                         String name, int color, Set<UUID> trackedBy) {}
    private record Tag(String name, int color, VirtualEntity display) {}

    private final GameRoom room;
    private final SchedulerAdapter scheduler;
    private final VirtualEntityManager entities;
    private final Map<UUID, Tag> tags = new HashMap<>();
    private TaskHandle task;
    private long generation;
    private long cycle;
    private long publishedCycle;
    private boolean running;

    MatchNameplates(GameRoom room, SchedulerAdapter scheduler, VirtualEntityManager entities) {
        this.room = room;
        this.scheduler = scheduler;
        this.entities = entities;
    }

    synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        long epoch = ++generation;
        task = scheduler.runGlobalTimer(() -> tick(epoch), 1L, 2L);
    }

    synchronized void stop() {
        running = false;
        generation++;
        if (task != null) {
            task.cancel();
            task = null;
        }
        clearTags();
    }

    synchronized void forgetPlayer(Player player) {
        for (Tag tag : tags.values()) {
            tag.display().destroyFor(player);
        }
        Tag own = tags.remove(player.getUniqueId());
        if (own != null) {
            entities.destroy(own.display());
        }
    }

    private void tick(long epoch) {
        final long batch;
        synchronized (this) {
            if (!running || generation != epoch) {
                return;
            }
            batch = ++cycle;
            if (!showNames()) {
                clearTags();
                return;
            }
        }
        // Snapshot every player on its own region before comparing players in different regions.
        var online = room.participantStates().stream().filter(state -> !state.isOffline())
                .map(PlayerGameState::player).filter(java.util.Objects::nonNull).toList();
        var frames = new ConcurrentHashMap<UUID, Frame>();
        var remaining = new AtomicInteger(online.size());
        if (online.isEmpty()) {
            publish(epoch, batch, frames);
        }
        for (Player player : online) {
            scheduler.runAtEntity(player, () -> {
                try {
                    UUID id = player.getUniqueId();
                    PlayerGameState state = room.participant(id);
                    if (player.isOnline() && state != null && !state.isOffline()) {
                        Location feet = player.getLocation();
                        var disguise = room.shapeshifters().appearance(id);
                        frames.put(id, new Frame(player, state, feet,
                                feet.clone().add(0, player.getHeight() + (state.markerColor() >= 0 ? 0.45D : 0.3D), 0),
                                disguise == null ? player.getName() : disguise.name(),
                                disguise == null ? state.markerColor() : disguise.color(),
                                player.getTrackedBy().stream().map(Player::getUniqueId).collect(Collectors.toUnmodifiableSet())));
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        publish(epoch, batch, frames);
                    }
                }
            });
        }
    }

    private synchronized void publish(long epoch, long batch, Map<UUID, Frame> frames) {
        if (!running || generation != epoch || batch <= publishedCycle || !showNames()) {
            return;
        }
        // A newer collection may still be waiting on another region. Keep displaying completed batches.
        publishedCycle = batch;
        frames.entrySet().removeIf(entry -> entry.getValue().state().isOffline()
                || room.participant(entry.getKey()) != entry.getValue().state()
                || Bukkit.getPlayer(entry.getKey()) != entry.getValue().player());
        for (Tag tag : tags.values()) {
            for (UUID id : Set.copyOf(tag.display().viewers())) {
                if (!frames.containsKey(id)) {
                    Player viewer = Bukkit.getPlayer(id);
                    if (viewer == null) {
                        tag.display().viewers().remove(id);
                    } else {
                        tag.display().destroyFor(viewer);
                    }
                }
            }
        }
        tags.entrySet().removeIf(entry -> {
            if (frames.containsKey(entry.getKey())) {
                return false;
            }
            entities.destroy(entry.getValue().display());
            return true;
        });
        for (var entry : frames.entrySet()) {
            Frame frame = entry.getValue();
            Tag previous = tags.get(entry.getKey());
            if (previous == null || !previous.name().equals(frame.name()) || previous.color() != frame.color()) {
                if (previous != null) {
                    entities.destroy(previous.display());
                }
                tags.put(entry.getKey(), new Tag(frame.name(), frame.color(), entities.create(EntityTypes.TEXT_DISPLAY, frame.head(), List.of(
                        new EntityData<>(10, EntityDataTypes.INT, 2), // position interpolation, in ticks
                        new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3), // Billboard.CENTER
                        new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, nameText(frame)),
                        new EntityData<>(25, EntityDataTypes.INT, 0), // transparent background
                        new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1) // shadow; SEE_THROUGH (0x02) stays off
                ))));
            }
        }
        for (Frame viewer : frames.values()) {
            scheduler.runAtEntity(viewer.player(), () -> refreshViewer(epoch, batch, viewer, frames));
        }
    }

    private synchronized void refreshViewer(long epoch, long batch, Frame viewer, Map<UUID, Frame> frames) {
        if (!current(epoch, batch) || !viewer.player().isOnline()
                || room.participant(viewer.state().playerId()) != viewer.state()
                || Bukkit.getPlayer(viewer.state().playerId()) != viewer.player()) {
            return;
        }
        Location origin = viewer.player().getLocation();
        for (var entry : tags.entrySet()) {
            VirtualEntity display = entry.getValue().display();
            Frame target = frames.get(entry.getKey());
            if (target != null && canShow(viewer, target, origin)) {
                // Update only this viewer: a hidden target must never leak name movement packets.
                display.teleportFor(viewer.player(), target.head());
                display.spawnFor(viewer.player());
            } else {
                display.destroyFor(viewer.player());
            }
        }
    }

    private boolean canShow(Frame viewer, Frame target, Location origin) {
        UUID viewerId = viewer.state().playerId();
        UUID targetId = target.state().playerId();
        if (viewerId.equals(targetId) || viewer.state().isOffline() || target.state().isOffline()
                || room.participant(targetId) != target.state()
                || Bukkit.getPlayer(targetId) != target.player()
                || (target.state().isDead() && !viewer.state().isDead())
                || !target.trackedBy().contains(viewerId) || !viewer.player().canSee(target.player())
                || room.ventManager().isVenting(targetId) || room.cameraManager().isWatching(targetId)
                || origin.getWorld() == null || !origin.getWorld().equals(target.feet().getWorld())) {
            return false;
        }
        if (room.state() == GameState.PLAYING && !viewer.state().isDead()) {
            double distance = origin.distanceSquared(target.feet());
            Faction faction = viewer.state().role().faction();
            if (!room.visionController().allowsDistance(faction, distance)
                    || (faction == Faction.CREWMATE && room.sabotage().lightsDown() && distance > 16.0D)) {
                return false;
            }
        }
        return showNames();
    }

    private boolean current(long epoch, long batch) {
        return running && generation == epoch && publishedCycle == batch && showNames();
    }

    private static Component nameText(Frame frame) {
        Component name = Component.text(frame.name());
        if (frame.color() < 0) {
            return name;
        }
        return name.append(Component.newline()).append(PlayerColors.label(frame.color()));
    }

    private boolean showNames() {
        return room.state() == GameState.PLAYING || room.state() == GameState.MEETING;
    }

    private void clearTags() {
        tags.values().forEach(tag -> entities.destroy(tag.display()));
        tags.clear();
    }
}
