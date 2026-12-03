package top.arcmc.amongus.camera;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.game.FreezeController;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.HotbarSnapshot;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.map.CameraConfig;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.packet.VirtualEntity;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.sabotage.SabotageManager;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.util.Keys;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class CameraManager {
    public static final int EXIT_SLOT = 0;
    public static final int PREVIOUS_SLOT = 1;
    public static final int NEXT_SLOT = 2;
    private static final long STATUS_REFRESH_TICKS = 20L;

    private static final List<EquipmentSlot> BODY_EQUIPMENT = List.of(
            EquipmentSlot.HAND, EquipmentSlot.OFF_HAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET);
    private static final Map<BodyChunk, Integer> BODY_CHUNK_USERS = new ConcurrentHashMap<>();

    private record BodyChunk(World world, int x, int z) {
        BodyChunk(Location location) {
            this(location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
        }
    }

    private record Model(VirtualEntity entity, long chunk) {
        Model(VirtualEntity entity) {
            this(entity, Chunk.getChunkKey(entity.location()));
        }
    }

    private record Displays(World world, Model console, Model consoleClick, List<Model> cameras) {}

    private static final class Session {
        final Location bodyLocation;
        final BodyChunk bodyChunk;
        final Mannequin body;
        final List<Runnable> continuations = new ArrayList<>();
        final java.util.concurrent.atomic.AtomicBoolean bodyRemoved = new java.util.concurrent.atomic.AtomicBoolean();
        final HotbarSnapshot hotbar;
        final boolean allowFlight;
        final boolean flying;
        final float flySpeed;
        final boolean invisible;
        final boolean collidable;
        volatile int view = -1;
        volatile CameraConfig.Camera lockedView;
        Component viewingStatus;
        TaskHandle statusTimer;
        boolean moving;
        boolean ending;
        boolean returnToBody;
        int failedReturns;

        Session(Player player, Location origin, Mannequin mannequin) {
            bodyLocation = origin;
            bodyChunk = new BodyChunk(origin);
            body = mannequin;
            hotbar = new HotbarSnapshot(player.getInventory());
            allowFlight = player.getAllowFlight();
            flying = player.isFlying();
            flySpeed = player.getFlySpeed();
            invisible = player.isInvisible();
            collidable = player.isCollidable();
        }
    }

    private final GameRoom room;
    private final JavaPlugin plugin;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final FreezeController freeze;
    private final PlayerVisibility visibility;
    private final VirtualEntityManager entities;
    private final CameraConfig config;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private volatile Displays displays;

    public CameraManager(GameRoom room, JavaPlugin plugin, Messages messages, SchedulerAdapter scheduler,
                         FreezeController freeze, PlayerVisibility visibility, VirtualEntityManager entities) {
        this.room = room;
        this.plugin = plugin;
        this.messages = messages;
        this.scheduler = scheduler;
        this.freeze = freeze;
        this.visibility = visibility;
        this.entities = entities;
        this.config = room.map().cameras();
    }

    public boolean isWatching(UUID id) {
        return sessions.containsKey(id);
    }

    public CameraConfig.Camera lockedView(UUID id) {
        Session session = sessions.get(id);
        return session == null ? null : session.lockedView;
    }

    public void refreshFlightLock(Player player) {
        if (isWatching(player.getUniqueId()) && player.isOnline() && player.getAllowFlight()) {
            player.setFlying(true);
            // Setting the speed also resends client abilities if flying was already true on the server.
            player.setFlySpeed(0.0F);
        }
    }

    public Mannequin bodyEntity(UUID id) {
        Session session = sessions.get(id);
        return session == null || session.bodyRemoved.get() ? null : session.body;
    }

    public Location bodyLocation(UUID id) {
        Session session = sessions.get(id);
        return session == null ? null : session.bodyLocation.clone();
    }

    public boolean isConsole(int entityId) {
        Displays current = displays;
        return current != null && current.consoleClick().entity().entityId() == entityId;
    }

    public boolean interactBlock(Player player, Block block) {
        if (!config.enabled() || room.state() != GameState.PLAYING || block.getWorld() != room.map().world()) {
            return false;
        }
        Location console = config.console().toLocation(block.getWorld());
        if (console.getBlockX() == block.getX() && console.getBlockZ() == block.getZ()
                && (console.getBlockY() == block.getY() || console.getBlockY() - 1 == block.getY())) {
            enter(player);
            return true;
        }
        return false;
    }

    public void enter(Player player) {
        UUID id = player.getUniqueId();
        PlayerGameState participant = room.participant(id);
        World world = room.map().world();
        if (!config.enabled() || world == null || player.getWorld() != world || participant == null
                || room.state() != GameState.PLAYING || freeze.isFrozen(id) || room.ventManager().isVenting(id)) {
            return;
        }
        if (player.getEyeLocation().distanceSquared(config.console().toLocation(world)) > 16.0D) {
            return;
        }
        synchronized (participant) {
            if (participant.isDead() || participant.isOffline() || isWatching(id)
                    || room.state() != GameState.PLAYING) {
                return;
            }
            if (room.sabotage().communicationsDown()) {
                player.sendActionBar(messages.chat("camera.communications-down"));
                return;
            }
            Location origin = player.getLocation();
            Session session;
            retainBodyChunk(new BodyChunk(origin));
            try {
                session = new Session(player, origin, spawnBody(player, origin));
            } catch (RuntimeException exception) {
                releaseBodyChunk(new BodyChunk(origin));
                plugin.getLogger().log(java.util.logging.Level.WARNING, "无法创建监控假体", exception);
                player.sendActionBar(messages.chat("camera.unavailable"));
                return;
            }
            sessions.put(id, session);
            room.visionController().onTargetUnavailable(id);
            visibility.hideFrom(player, List.copyOf(Bukkit.getOnlinePlayers()));
            player.closeInventory();
            player.setInvisible(true);
            player.setCollidable(false);
            player.setAllowFlight(true);
            refreshFlightLock(player);
            var inventory = player.getInventory();
            HotbarSnapshot.clearAfter(inventory, NEXT_SLOT);
            // Leave the hand empty until the player chooses a control.
            inventory.setHeldItemSlot(NEXT_SLOT + 1);
            freeze.freeze(player, origin);
            session.statusTimer = scheduler.runAtEntityTimer(player, () -> {
                if (sessions.get(id) == session && player.isOnline() && room.state() == GameState.PLAYING) {
                    player.sendActionBar(session.viewingStatus);
                }
            }, STATUS_REFRESH_TICKS, STATUS_REFRESH_TICKS);
            moveTo(player, session, 0);
        }
    }

    private Mannequin spawnBody(Player player, Location origin) {
        return origin.getWorld().spawn(origin, Mannequin.class, body -> {
            body.setProfile(ResolvableProfile.resolvableProfile(player.getPlayerProfile()));
            body.setDescription(Component.empty());
            body.setCustomNameVisible(false);
            body.setImmovable(true);
            body.setAI(false);
            body.setGravity(false);
            body.setSilent(true);
            body.setInvulnerable(true);
            body.setCollidable(false);
            body.setPersistent(false);
            body.getPersistentDataContainer().set(Keys.CAMERA_BODY_ROOM, PersistentDataType.STRING, room.map().id());
            for (EquipmentSlot slot : BODY_EQUIPMENT) {
                ItemStack item = player.getInventory().getItem(slot);
                if (item != null && !SabotageManager.isMenuItem(item) && !Keys.isKillBone(item)) {
                    body.getEquipment().setItem(slot, item.clone(), true);
                }
            }
        });
    }

    public void onReconnect(Player player) {
        refreshViewer(player);
        UUID viewer = player.getUniqueId();
        sessions.forEach((owner, session) -> {
            if (!owner.equals(viewer)) {
                Player watching = Bukkit.getPlayer(owner);
                if (watching != null) {
                    visibility.hideFrom(watching, List.of(player));
                }
            }
        });
    }

    public boolean handleSlot(Player player, int slot) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || slot < EXIT_SLOT || slot > lastControlSlot()) {
            return false;
        }
        if (slot == EXIT_SLOT) {
            if (!session.ending) {
                stop(player, true, () -> player.sendActionBar(messages.chat("camera.exited")));
            }
        } else if (!session.moving && !session.ending && session.view >= 0 && room.state() == GameState.PLAYING) {
            int direction = slot == PREVIOUS_SLOT && lastControlSlot() == NEXT_SLOT ? -1 : 1;
            int next = neighbor(session.view, direction, config.points().size());
            if (next != session.view) {
                moveTo(player, session, next);
            }
        }
        return true;
    }

    private int lastControlSlot() {
        return Math.min(NEXT_SLOT, config.points().size() - 1);
    }

    private static int neighbor(int view, int direction, int count) {
        return Math.floorMod(view + direction, count);
    }

    private void moveTo(Player player, Session session, int index) {
        CameraConfig.Camera camera = config.points().get(index);
        Location view = camera.viewLocation(session.bodyLocation.getWorld());
        Location feet = view.subtract(0.0D, player.getEyeHeight(true), 0.0D);
        session.lockedView = null;
        session.moving = true;
        updateControls(player, session, index);
        freeze.teleport(player, feet, success -> runOnPlayer(player, () -> {
            if (sessions.get(player.getUniqueId()) != session) {
                return;
            }
            session.moving = false;
            if (session.ending) {
                finishStop(player, session);
            } else if (!success || room.state() != GameState.PLAYING || room.sabotage().communicationsDown()) {
                player.sendActionBar(messages.chat("camera.unavailable"));
                stop(player, true, null);
            } else {
                attach(player, session, index);
            }
        }));
    }

    private synchronized void attach(Player player, Session session, int index) {
        Displays current = displays;
        if (current == null || sessions.get(player.getUniqueId()) != session) {
            stop(player, true, null);
            return;
        }
        int previousView = session.view;
        session.view = index;
        // Keeping the local player as the camera preserves the client's normal item hotbar.
        session.lockedView = config.points().get(index);
        current.cameras().get(index).entity().destroyFor(player);
        updateGlow(previousView);
        updateGlow(index);
        refreshViewer(player);
        updateControls(player, session, index);
    }

    private void updateControls(Player player, Session session, int index) {
        int size = config.points().size();
        int lastSlot = session.moving ? EXIT_SLOT : lastControlSlot();
        String previous = lastSlot == NEXT_SLOT ? config.points().get(neighbor(index, -1, size)).room() : "";
        String next = lastSlot > EXIT_SLOT ? config.points().get(neighbor(index, 1, size)).room() : "";
        var inventory = player.getInventory();
        inventory.setItem(EXIT_SLOT, control(Material.IRON_DOOR, "camera.exit"));
        ItemStack nextControl = lastSlot > EXIT_SLOT ? control(Material.SPECTRAL_ARROW, "camera.next", "room", next) : null;
        inventory.setItem(PREVIOUS_SLOT, lastSlot == NEXT_SLOT
                ? control(Material.ARROW, "camera.previous", "room", previous) : nextControl);
        inventory.setItem(NEXT_SLOT, lastSlot == NEXT_SLOT ? nextControl : null);
        String statusKey = switch (lastSlot) {
            case PREVIOUS_SLOT -> "camera.viewing-one-switch";
            case NEXT_SLOT -> "camera.viewing";
            default -> "camera.viewing-exit-only";
        };
        session.viewingStatus = messages.component(statusKey, "room", config.points().get(index).room(),
                "previous", previous, "next", next);
        player.sendActionBar(session.viewingStatus);
    }

    private ItemStack control(Material material, String key, Object... arguments) {
        ItemStack item = ItemBuilder.of(material).name(messages.component(key, arguments))
                .lore(List.of(messages.component("camera.controls"))).hideAll().build();
        item.editMeta(meta -> meta.getPersistentDataContainer().set(Keys.CAMERA_CONTROL, PersistentDataType.BYTE, (byte) 1));
        return item;
    }

    public void stopForTransition(Player player, Runnable continuation) {
        stop(player, false, continuation);
    }

    public void returnToConsole(Player player, Runnable continuation) {
        stop(player, true, continuation);
    }

    public void onKilled(Player victim, Runnable applyDeath) {
        Runnable killed = () -> {
            victim.sendMessage(messages.chat("camera.body-killed"));
            applyDeath.run();
        };
        Session session = sessions.get(victim.getUniqueId());
        if (session != null) {
            removeBody(session);
            stop(victim, true, killed);
        } else {
            applyDeath.run();
        }
    }

    public void onCommunicationsDown() {
        for (UUID id : sessions.keySet()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                scheduler.runAtEntity(player, () -> stop(player, true,
                        () -> player.sendActionBar(messages.chat("camera.communications-down"))));
            }
        }
    }

    private void stop(Player player, boolean returnToBody, Runnable continuation) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            if (continuation != null) {
                continuation.run();
            }
            return;
        }
        if (continuation != null) {
            session.continuations.add(continuation);
        }
        if (!session.ending) {
            session.ending = true;
            session.returnToBody = returnToBody;
            detach(player, session);
            var inventory = player.getInventory();
            inventory.setItem(PREVIOUS_SLOT, null);
            inventory.setItem(NEXT_SLOT, null);
        } else if (!returnToBody) {
            session.returnToBody = false;
        }
        if (!session.moving) {
            finishStop(player, session);
        }
    }

    private void finishStop(Player player, Session session) {
        UUID id = player.getUniqueId();
        PlayerGameState participant = room.participant(id);
        if (!session.returnToBody || room.state() != GameState.PLAYING || participant == null) {
            cleanPlayer(player, session);
            return;
        }

        // Leave the frozen, hidden player in place until a return teleport succeeds.
        Location destination = session.failedReturns < 2 ? session.bodyLocation
                : participant.entrance().toLocation(session.bodyLocation.getWorld());
        session.moving = true;
        freeze.teleport(player, destination, success -> runOnPlayer(player, () -> {
            if (sessions.get(id) != session) {
                return;
            }
            session.moving = false;
            if (success || !session.returnToBody || room.state() != GameState.PLAYING) {
                cleanPlayer(player, session);
            } else if (++session.failedReturns <= 2) {
                finishStop(player, session);
            } else if (participant.isDead()) {
                cleanPlayer(player, session);
            } else {
                session.failedReturns = 0;
                session.ending = false;
                session.continuations.clear();
                player.sendActionBar(messages.chat("camera.return-failed"));
            }
        }));
    }

    public Location onQuit(Player player) {
        UUID id = player.getUniqueId();
        Session session = sessions.get(id);
        if (session != null) {
            detach(player, session);
            session.continuations.clear();
            cleanPlayer(player, session);
        }
        forgetViewer(id);
        return session == null ? null : session.bodyLocation.clone();
    }

    private void forgetViewer(UUID id) {
        Displays current = displays;
        if (current != null) {
            current.console().entity().viewers().remove(id);
            current.consoleClick().entity().viewers().remove(id);
            for (Model camera : current.cameras()) {
                camera.entity().viewers().remove(id);
            }
        }
    }

    private synchronized void detach(Player player, Session session) {
        int view = session.view;
        session.view = -1;
        session.lockedView = null;
        if (session.statusTimer != null) {
            session.statusTimer.cancel();
            session.statusTimer = null;
        }
        if (view >= 0 && player.isOnline()) {
            player.sendActionBar(Component.empty());
        }
        updateGlow(view);
        refreshViewer(player);
    }

    private void cleanPlayer(Player player, Session session) {
        UUID id = player.getUniqueId();
        if (!sessions.remove(id, session)) {
            return;
        }
        removeBody(session);
        freeze.unfreeze(player);
        session.hotbar.restore(player.getInventory());
        player.setAllowFlight(session.allowFlight);
        player.setFlying(session.flying);
        player.setFlySpeed(session.flySpeed);
        player.setCollidable(session.collidable);
        player.setInvisible(session.invisible);
        PlayerGameState state = room.participant(id);
        if (state != null && !state.isDead()) {
            visibility.showToAllOnline(player);
        }
        for (Runnable continuation : List.copyOf(session.continuations)) {
            continuation.run();
        }
    }

    private void retainBodyChunk(BodyChunk chunk) {
        BODY_CHUNK_USERS.compute(chunk, (key, count) -> {
            if (count == null) {
                key.world().addPluginChunkTicket(key.x(), key.z(), plugin);
                return 1;
            }
            return count + 1;
        });
    }

    private void releaseBodyChunk(BodyChunk chunk) {
        BODY_CHUNK_USERS.computeIfPresent(chunk, (key, count) -> {
            if (count == 1) {
                key.world().removePluginChunkTicket(key.x(), key.z(), plugin);
                return null;
            }
            return count - 1;
        });
    }

    private void removeBody(Session session) {
        if (!session.bodyRemoved.compareAndSet(false, true)) {
            return;
        }
        if (scheduler.isOwnedByCurrentRegion(session.body)) {
            session.body.remove();
            releaseBodyChunk(session.bodyChunk);
        } else {
            scheduler.runAtRegion(session.bodyLocation, () -> {
                session.body.remove();
                releaseBodyChunk(session.bodyChunk);
            });
        }
    }

    private void runOnPlayer(Player player, Runnable task) {
        if (scheduler.isOwnedByCurrentRegion(player)) {
            task.run();
        } else {
            scheduler.runAtEntity(player, task);
        }
    }

    public synchronized void prepareDisplays() {
        World world = room.map().world();
        if (displays != null || !config.enabled() || world == null) {
            return;
        }
        Location console = config.console().toLocation(world);
        Model model = new Model(entities.create(EntityTypes.ITEM_DISPLAY, console.clone().add(0, 0.55D, 0),
                modelMetadata(Material.SPYGLASS, true)));
        Model click = new Model(entities.create(EntityTypes.INTERACTION, console.clone().subtract(0, 0.35D, 0),
                List.of(new EntityData<>(8, EntityDataTypes.FLOAT, 1.2F),
                        new EntityData<>(9, EntityDataTypes.FLOAT, 1.65F))));
        List<Model> cameras = config.points().stream()
                .map(camera -> new Model(entities.create(EntityTypes.ITEM_DISPLAY, camera.model().toLocation(world),
                        modelMetadata(Material.ENDER_EYE, false))))
                .toList();
        displays = new Displays(world, model, click, cameras);
        for (PlayerGameState participant : room.participantStates()) {
            Player player = participant.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> refreshViewer(player));
            }
        }
    }

    public synchronized void clearDisplays() {
        Displays current = displays;
        displays = null;
        if (current == null) {
            return;
        }
        entities.destroy(current.console().entity());
        entities.destroy(current.consoleClick().entity());
        for (Model camera : current.cameras()) {
            entities.destroy(camera.entity());
        }
    }

    private void updateGlow(int index) {
        Displays current = displays;
        if (current != null && index >= 0) {
            boolean watched = sessions.values().stream().anyMatch(session -> session.view == index);
            current.cameras().get(index).entity().updateMetadata(modelMetadata(Material.ENDER_EYE, watched));
        }
    }

    private static List<EntityData<?>> modelMetadata(Material item, boolean glowing) {
        return List.of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) (glowing ? 0x40 : 0)),
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(0.65F, 0.65F, 0.65F)),
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(22, EntityDataTypes.INT, item == Material.SPYGLASS ? 0x55FF55 : 0xFF3333),
                new EntityData<>(23, EntityDataTypes.ITEMSTACK,
                        SpigotConversionUtil.fromBukkitItemStack(new ItemStack(item))));
    }

    public void onChunk(Player player, World world, long chunk, boolean sent) {
        Displays current = displays;
        if (current == null || current.world() != world) {
            return;
        }
        scheduler.runAtEntity(player, () -> {
            if (displays == current && player.isOnline() && player.getWorld() == world) {
                syncViewer(player, current, chunk, sent);
            }
        });
    }

    private void refreshViewer(Player player) {
        Displays current = displays;
        if (current != null && player.isOnline() && player.getWorld() == current.world()) {
            syncViewer(player, current, null, true);
        }
    }

    private void syncViewer(Player player, Displays current, Long chunk, boolean sent) {
        Session session = sessions.get(player.getUniqueId());
        int hidden = session == null ? -1 : session.view;
        syncModel(player, current.console(), chunk, sent);
        syncModel(player, current.consoleClick(), chunk, sent);
        for (int i = 0; i < current.cameras().size(); i++) {
            syncModel(player, current.cameras().get(i), chunk, sent && i != hidden);
        }
    }

    private void syncModel(Player player, Model model, Long chunk, boolean visible) {
        if (chunk != null && model.chunk() != chunk) {
            return;
        }
        if (visible && player.isChunkSent(model.chunk())) {
            model.entity().spawnFor(player);
        } else {
            model.entity().destroyFor(player);
        }
    }
}
