package top.arcmc.amongus.camera;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.sound.Sound;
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
import top.arcmc.amongus.config.PluginConfig;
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
import top.arcmc.amongus.util.PlayerColors;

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
        List<CameraConfig.Camera> views;
        boolean overview;
        boolean ventMap;
        boolean meetingMap;
        Location markerLocation;
        VirtualEntity label;
        final List<VirtualEntity> beacon = new ArrayList<>();
        final List<VirtualEntity> roomLabels = new ArrayList<>();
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
    private final PluginConfig pluginConfig;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private volatile Map<UUID, Location> meetingPositions = Map.of();
    private volatile Displays displays;

    public CameraManager(GameRoom room, JavaPlugin plugin, Messages messages, SchedulerAdapter scheduler,
                         FreezeController freeze, PlayerVisibility visibility, VirtualEntityManager entities, PluginConfig pluginConfig) {
        this.room = room;
        this.plugin = plugin;
        this.messages = messages;
        this.scheduler = scheduler;
        this.freeze = freeze;
        this.visibility = visibility;
        this.entities = entities;
        this.config = room.map().cameras();
        this.pluginConfig = pluginConfig;
    }

    public boolean isWatching(UUID id) {
        return sessions.containsKey(id);
    }

    public boolean isVentMap(UUID id) {
        Session session = sessions.get(id);
        return session != null && session.ventMap;
    }

    public boolean canTravelVent(UUID id) {
        if (freeze.isTeleporting(id)) return false;
        Session session = sessions.get(id);
        return session == null || !session.ventMap || !session.moving && !session.ending;
    }

    /** Queue these snapshots before any meeting cleanup/teleport on the same owning entities. */
    public void rememberMeetingPositions() {
        Map<UUID, Location> positions = new ConcurrentHashMap<>();
        meetingPositions = positions;
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player == null) continue;
            Runnable capture = () -> {
                if (meetingPositions != positions || room.state() != GameState.MEETING
                        || room.participant(state.playerId()) != state || !player.isOnline()
                        || Bukkit.getPlayer(state.playerId()) != player) return;
                Location at = room.ventManager().currentLocation(state.playerId());
                if (at == null) at = bodyLocation(state.playerId());
                positions.put(state.playerId(), (at == null ? player.getLocation() : at).clone());
            };
            // exitAll performs owned exits inline, so owned snapshots must also run now.
            if (scheduler.isOwnedByCurrentRegion(player)) capture.run();
            else scheduler.runAtEntity(player, capture);
        }
    }

    public void giveMapItem(Player player, int slot) {
        if (config.mapPoints().isEmpty()) return;
        ItemStack item = ItemBuilder.of(Material.MAP).name(messages.component("map-view.item"))
                .lore(List.of(messages.component("map-view.item-lore"))).hideAll().build();
        item.editMeta(meta -> meta.getPersistentDataContainer().set(Keys.MAP_VIEW, PersistentDataType.BYTE, (byte) 1));
        player.getInventory().setItem(slot, item);
    }

    /** Only the owner receives these full-bright beacon-style display columns. */
    public void updateVentBeacon(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.ventMap || session.ending) return;
        updateMapBeacon(player, session);
    }

    private void updateMapBeacon(Player player, Session session) {
        if (!session.overview || session.ending) return;
        for (VirtualEntity beam : session.beacon) entities.destroy(beam);
        session.beacon.clear();
        Location vent = session.ventMap ? room.ventManager().currentLocation(player.getUniqueId()) : session.markerLocation;
        if (vent == null) return;
        // Display spawn rotation rotates its scaled Y axis too. Body look angles must
        // never be inherited by a world-vertical location marker.
        vent = vent.clone();
        vent.setYaw(0);
        vent.setPitch(0);
        CameraConfig.Camera view = session.lockedView == null ? session.views.getFirst() : session.lockedView;
        float height = (float) Math.max(1, Math.min(18, (view.view().y() - vent.getY()) * 0.35D));
        int color = session.meetingMap ? 0xFFD700 : 0x00FFFF;
        for (float width : List.of(0.50F, 1.20F)) {
            var data = SpigotConversionUtil.fromBukkitBlockData((width < 1.0F ? Material.SEA_LANTERN : Material.CYAN_STAINED_GLASS).createBlockData());
            VirtualEntity beam = entities.create(EntityTypes.BLOCK_DISPLAY, vent.clone().add(-width / 2, 0, -width / 2), List.of(
                    new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x40),
                    new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(width, height, width)),
                    new EntityData<>(16, EntityDataTypes.INT, 0x00F000F0),
                    new EntityData<>(17, EntityDataTypes.FLOAT, 8.0F),
                    new EntityData<>(22, EntityDataTypes.INT, color),
                    new EntityData<>(23, EntityDataTypes.BLOCK_STATE, data.getGlobalId())));
            session.beacon.add(beam);
            beam.spawnFor(player);
        }
        int base = SpigotConversionUtil.fromBukkitBlockData(Material.GOLD_BLOCK.createBlockData()).getGlobalId();
        for (boolean alongX : List.of(true, false)) {
            float x = alongX ? 3.0F : 0.35F;
            float z = alongX ? 0.35F : 3.0F;
            VirtualEntity cross = entities.create(EntityTypes.BLOCK_DISPLAY, vent.clone().add(-x / 2, 0.1D, -z / 2), List.of(
                    new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x40),
                    new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(x, 0.1F, z)),
                    new EntityData<>(16, EntityDataTypes.INT, 0x00F000F0),
                    new EntityData<>(17, EntityDataTypes.FLOAT, 8.0F),
                    new EntityData<>(22, EntityDataTypes.INT, color),
                    new EntityData<>(23, EntityDataTypes.BLOCK_STATE, base)));
            session.beacon.add(cross);
            cross.spawnFor(player);
        }
        String key = session.ventMap ? "map-view.marker-vent" : session.meetingMap ? "map-view.marker-meeting" : "map-view.marker-self";
        Location caption = vent.clone().add(0, Math.max(4, Math.min(12, height * 0.1D)), 0);
        float captionScale = mapTextScale(player, caption, 8.0F);
        VirtualEntity label = entities.create(EntityTypes.TEXT_DISPLAY, caption, List.of(
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(captionScale, captionScale, captionScale)),
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(16, EntityDataTypes.INT, 0x00F000F0),
                new EntityData<>(17, EntityDataTypes.FLOAT, 8.0F),
                new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, messages.component(key)),
                new EntityData<>(25, EntityDataTypes.INT, 0x99000000),
                new EntityData<>(27, EntityDataTypes.BYTE, (byte) 3)));
        session.beacon.add(label);
        label.spawnFor(player);
    }

    public void toggleMap(Player player) {
        UUID id = player.getUniqueId();
        Session existing = sessions.get(id);
        if (existing != null) {
            if (existing.overview && !existing.ending) stop(player, true, null);
            return;
        }
        PlayerGameState state = room.participant(id);
        boolean vent = room.ventManager().isVenting(id);
        boolean meeting = room.state() == GameState.MEETING && room.meetingManager().isActive();
        if (room.shapeshifters().locked(id) || config.mapPoints().isEmpty() || room.state() != GameState.PLAYING && !meeting || state == null
                || state.isDead() || state.isOffline() || player.getWorld() != room.map().world()
                || freeze.isFrozen(id) && !vent && !meeting || freeze.isTeleporting(id)) return;
        synchronized (state) {
            if (state.isDead() || state.isOffline() || room.participant(id) != state || isWatching(id)) return;
            if (!meeting && room.sabotage().communicationsDown()) {
                sendCameraStatus(player, messages.chat("camera.communications-down"));
                return;
            }
            startSession(player, vent ? room.ventManager().currentLocation(id) : player.getLocation(), true, vent);
        }
    }

    public CameraConfig.Camera lockedView(UUID id) {
        Session session = sessions.get(id);
        // Overview angles are only the initial orientation; monitoring cameras stay locked.
        return session == null || session.overview ? null : session.lockedView;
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
                || room.state() != GameState.PLAYING || freeze.isFrozen(id) || room.ventManager().isVenting(id)
                || room.shapeshifters().locked(id)) {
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
                sendCameraStatus(player, messages.chat("camera.communications-down"));
                return;
            }
            startSession(player, player.getLocation(), false, false);
        }
    }

    private void startSession(Player player, Location origin, boolean overview, boolean ventMap) {
            if (origin == null) return;
            // A frozen, gravity-free mannequin cannot finish the jump the player was making.
            // Resolve its feet before saving any gameplay/return/label coordinates.
            if (!ventMap && room.state() != GameState.MEETING) {
                origin = groundedBodyLocation(origin);
                if (origin == null) {
                    sendCameraStatus(player, messages.chat("camera.ground-required"));
                    return;
                }
            }
            UUID id = player.getUniqueId();
            Session session;
            if (!ventMap) retainBodyChunk(new BodyChunk(origin));
            try {
                session = new Session(player, origin, ventMap ? null : spawnBody(player, origin));
            } catch (RuntimeException exception) {
                if (!ventMap) releaseBodyChunk(new BodyChunk(origin));
                plugin.getLogger().log(java.util.logging.Level.WARNING, "无法创建监控假体", exception);
                sendCameraStatus(player, messages.chat("camera.unavailable"));
                return;
            }
            session.overview = overview;
            session.ventMap = ventMap;
            session.meetingMap = overview && room.state() == GameState.MEETING;
            session.markerLocation = (session.meetingMap ? meetingPositions.getOrDefault(id, origin) : origin).clone();
            session.views = overview ? ventMap ? List.of(config.ventMapPoint()) : config.mapPoints() : config.points();
            if (!ventMap) session.label = createBodyLabel(player, origin);
            sessions.put(id, session);
            room.visionController().onTargetUnavailable(id);
            visibility.hideFrom(player, List.copyOf(Bukkit.getOnlinePlayers()));
            player.closeInventory();
            player.setInvisible(true);
            player.setCollidable(false);
            player.setAllowFlight(true);
            refreshFlightLock(player);
            var inventory = player.getInventory();
            if (!ventMap) HotbarSnapshot.clearAfter(inventory, NEXT_SLOT);
            // Leave the hand empty until the player chooses a control.
            if (!ventMap) inventory.setHeldItemSlot(NEXT_SLOT + 1);
            freeze.freeze(player, origin);
            session.statusTimer = scheduler.runAtEntityTimer(player, () -> {
                if (sessions.get(id) == session && player.isOnline() && viewingPhase(session)) {
                    sendCameraStatus(player, session.viewingStatus);
                    refreshBodyLabel(session);
                }
            }, STATUS_REFRESH_TICKS, STATUS_REFRESH_TICKS);
            moveTo(player, session, 0);
    }

    public Location groundedBodyLocation(Location origin) {
        World world = origin.getWorld();
        double highest = Double.NEGATIVE_INFINITY;
        double minX = origin.getX() - 0.3D, maxX = origin.getX() + 0.3D;
        double minZ = origin.getZ() - 0.3D, maxZ = origin.getZ() + 0.3D;
        int bottom = Math.max(world.getMinHeight(), (int)Math.floor(origin.getY() - 4.0D) - 1);
        int top = Math.min(world.getMaxHeight() - 1, (int)Math.floor(origin.getY() + 1e-6D));
        // Use the whole foot area: point rays can miss a fence/post under the edge of a player.
        for (int x = (int)Math.floor(minX); x <= (int)Math.floor(maxX - 1e-6D); x++) {
            for (int z = (int)Math.floor(minZ); z <= (int)Math.floor(maxZ - 1e-6D); z++) {
                Location column = new Location(world, x, origin.getY(), z);
                if (scheduler.isFolia() && !Bukkit.isOwnedByCurrentRegion(column)) continue;
                for (int y = top; y >= bottom; y--) {
                    for (var box : world.getBlockAt(x, y, z).getCollisionShape().getBoundingBoxes()) {
                        double surface = y + box.getMaxY();
                        if (surface > origin.getY() + 1e-6D || surface < origin.getY() - 4.0D) continue;
                        if (x + box.getMaxX() > minX && x + box.getMinX() < maxX
                                && z + box.getMaxZ() > minZ && z + box.getMinZ() < maxZ) {
                            highest = Math.max(highest, surface);
                        }
                    }
                }
            }
        }
        if (!Double.isFinite(highest)) return null;
        Location feet = origin.clone();
        feet.setY(highest);
        return feet;
    }

    private VirtualEntity createBodyLabel(Player player, Location origin) {
        PlayerGameState state = room.participant(player.getUniqueId());
        var skin = room.shapeshifters().appearance(player.getUniqueId());
        return entities.create(EntityTypes.TEXT_DISPLAY, origin.clone().add(0, 2.25D, 0),
                bodyLabelData(skin == null ? player.getName() : skin.name(),
                        skin != null ? skin.color() : state == null ? -1 : state.markerColor()));
    }

    private static List<EntityData<?>> bodyLabelData(String playerName, int color) {
        Component name = Component.text(playerName);
        if (color >= 0) name = name.append(Component.newline()).append(PlayerColors.label(color));
        return List.of(
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, name),
                new EntityData<>(25, EntityDataTypes.INT, 0),
                new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1));
    }

    public void restoreBodyAppearance(Player owner, PlayerGameState state) {
        Session session = sessions.get(state.playerId());
        if (session == null || session.body == null || session.bodyRemoved.get()) return;
        scheduler.runAtEntity(session.body, () -> {
            if (session.bodyRemoved.get() || sessions.get(state.playerId()) != session) return;
            session.body.setProfile(ResolvableProfile.resolvableProfile(owner.getPlayerProfile()));
            session.body.getEquipment().setHelmet(GameRoom.colorHelmet(state.markerColor()));
            if (session.label != null) session.label.updateMetadata(bodyLabelData(owner.getName(), state.markerColor()));
        });
    }

    private void refreshBodyLabel(Session session) {
        if (session.body == null || session.label == null || session.bodyRemoved.get()) return;
        scheduler.runAtEntity(session.body, () -> {
            var tracked = session.body.getTrackedBy().stream().map(Player::getUniqueId).collect(java.util.stream.Collectors.toSet());
            for (PlayerGameState state : room.participantStates()) {
                Player viewer = state.player();
                if (viewer == null) continue;
                scheduler.runAtEntity(viewer, () -> {
                    if (session.bodyRemoved.get() || !viewer.isOnline() || state.isOffline()
                            || room.participant(state.playerId()) != state || Bukkit.getPlayer(state.playerId()) != viewer) return;
                    boolean visible = tracked.contains(state.playerId()) && viewer.canSee(session.body)
                            && viewer.getWorld() == session.bodyLocation.getWorld()
                            && (state.isDead() || room.visionController().allowsDistance(state.role().faction(),
                                    viewer.getLocation().distanceSquared(session.bodyLocation)))
                            && (state.isDead() || state.role().faction() != top.arcmc.amongus.role.Faction.CREWMATE
                                    || !room.sabotage().lightsDown() || viewer.getLocation().distanceSquared(session.bodyLocation) <= 16);
                    if (visible) session.label.spawnFor(viewer); else session.label.destroyFor(viewer);
                });
            }
        });
    }

    private Mannequin spawnBody(Player player, Location origin) {
        return origin.getWorld().spawn(origin, Mannequin.class, body -> {
            var skin = room.shapeshifters().appearance(player.getUniqueId());
            body.setProfile(skin == null ? ResolvableProfile.resolvableProfile(player.getPlayerProfile()) : skin.bodyProfile());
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
                if (skin != null && slot == EquipmentSlot.HEAD) {
                    body.getEquipment().setHelmet(skin.helmet());
                } else if (item != null && !SabotageManager.isMenuItem(item) && !Keys.isKillBone(item)
                        && !Keys.isShiftItem(item) && !(skin != null && item.getType().name().endsWith("_DYE"))) {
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
        if (session == null || session.ventMap || slot < EXIT_SLOT || slot > lastControlSlot(session)) {
            return false;
        }
        if (slot == EXIT_SLOT) {
            if (!session.ending) {
                stop(player, true, () -> sendCameraStatus(player, messages.chat("camera.exited")));
            }
        } else if (!session.moving && !session.ending && session.view >= 0 && viewingPhase(session)) {
            int direction = slot == PREVIOUS_SLOT && lastControlSlot(session) == NEXT_SLOT ? -1 : 1;
            int next = neighbor(session.view, direction, session.views.size());
            if (next != session.view) {
                moveTo(player, session, next);
            }
        }
        return true;
    }

    private int lastControlSlot(Session session) {
        return Math.min(NEXT_SLOT, session.views.size() - 1);
    }

    private static int neighbor(int view, int direction, int count) {
        return Math.floorMod(view + direction, count);
    }

    private boolean viewingPhase(Session session) {
        return room.state() == (session.meetingMap ? GameState.MEETING : GameState.PLAYING);
    }

    private void moveTo(Player player, Session session, int index) {
        CameraConfig.Camera camera = session.views.get(index);
        Location view = camera.viewLocation(session.bodyLocation.getWorld());
        Location feet = view.subtract(0.0D, player.getEyeHeight(true), 0.0D);
        if (feet.getY() < feet.getWorld().getMinHeight() || feet.getY() + player.getEyeHeight(true) >= feet.getWorld().getMaxHeight()) {
            sendCameraStatus(player, messages.chat("camera.unavailable"));
            stop(player, true, null);
            return;
        }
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
            } else if (!success || !viewingPhase(session) || !session.meetingMap && room.sabotage().communicationsDown()) {
                sendCameraStatus(player, messages.chat("camera.unavailable"));
                stop(player, true, null);
            } else {
                attach(player, session, index);
            }
        }));
    }

    private synchronized void attach(Player player, Session session, int index) {
        Displays current = displays;
        if ((!session.overview && current == null) || sessions.get(player.getUniqueId()) != session) {
            stop(player, true, null);
            return;
        }
        int previousView = session.view;
        session.view = index;
        if (session.overview && previousView < 0) {
            Sound sound = pluginConfig.mapOpenSound();
            if (sound.volume() > 0) player.playSound(sound, Sound.Emitter.self());
        }
        // Keeping the local player as the camera preserves the client's normal item hotbar.
        session.lockedView = session.views.get(index);
        if (!session.overview) {
            current.cameras().get(index).entity().destroyFor(player);
            updateGlow(previousView);
            updateGlow(index);
        }
        refreshViewer(player);
        updateControls(player, session, index);
        refreshBodyLabel(session);
        if (session.overview) {
            updateMapBeacon(player, session);
            showRoomLabels(player, session);
        }
    }

    private void showRoomLabels(Player player, Session session) {
        for (int index = 0; index < config.rooms().size(); index++) {
                CameraConfig.RoomLabel roomLabel = config.rooms().get(index);
                Location at = roomLabel.label().toLocation(session.bodyLocation.getWorld());
                float scale = mapTextScale(player, at, roomLabel.scale());
                List<EntityData<?>> metadata = List.of(
                        new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)),
                        new EntityData<>(15, EntityDataTypes.BYTE, (byte)3),
                        new EntityData<>(16, EntityDataTypes.INT, 0x00F000F0),
                        new EntityData<>(17, EntityDataTypes.FLOAT, 8.0F),
                        new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, top.arcmc.amongus.util.Text.parse(roomLabel.name())),
                        new EntityData<>(25, EntityDataTypes.INT, 0x88000000),
                        new EntityData<>(27, EntityDataTypes.BYTE, (byte)3));
                if (index == session.roomLabels.size()) session.roomLabels.add(entities.create(EntityTypes.TEXT_DISPLAY, at, metadata));
                else session.roomLabels.get(index).updateMetadata(metadata);
                session.roomLabels.get(index).spawnFor(player);
        }
    }

    private static float mapTextScale(Player player, Location at, float base) {
        Location eye = player.getEyeLocation();
        return mapTextScale(base, eye.getWorld() == at.getWorld() ? eye.distance(at) : 0.0D);
    }

    private static float mapTextScale(float base, double distance) {
        // Client FOV is not sent to servers; keep text readable at high altitude
        // with a generous baseline and bounded distance compensation.
        return (float) (base * Math.max(1.0D, Math.min(3.0D, distance / 64.0D)));
    }

    private void sendCameraStatus(Player player, Component status) {
        // MeetingManager owns the action bar throughout the meeting, including map transitions.
        if (room.state() != GameState.MEETING) player.sendActionBar(status);
    }
    private void updateControls(Player player, Session session, int index) {
        if (session.ventMap) {
            session.viewingStatus = messages.component("map-view.vent-viewing");
            sendCameraStatus(player, session.viewingStatus);
            return;
        }
        int size = session.views.size();
        int lastSlot = session.moving ? EXIT_SLOT : lastControlSlot(session);
        String previous = lastSlot == NEXT_SLOT ? session.views.get(neighbor(index, -1, size)).room() : "";
        String next = lastSlot > EXIT_SLOT ? session.views.get(neighbor(index, 1, size)).room() : "";
        var inventory = player.getInventory();
        inventory.setItem(EXIT_SLOT, control(Material.IRON_DOOR, session.overview ? "map-view.exit" : "camera.exit"));
        ItemStack nextControl = lastSlot > EXIT_SLOT ? control(Material.SPECTRAL_ARROW, "camera.next", "room", next) : null;
        inventory.setItem(PREVIOUS_SLOT, lastSlot == NEXT_SLOT
                ? control(Material.ARROW, "camera.previous", "room", previous) : nextControl);
        inventory.setItem(NEXT_SLOT, lastSlot == NEXT_SLOT ? nextControl : null);
        String statusKey = switch (lastSlot) {
            case PREVIOUS_SLOT -> "camera.viewing-one-switch";
            case NEXT_SLOT -> "camera.viewing";
            default -> "camera.viewing-exit-only";
        };
        session.viewingStatus = messages.component(statusKey, "room", session.views.get(index).room(),
                "previous", previous, "next", next);
        sendCameraStatus(player, session.viewingStatus);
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
                        () -> sendCameraStatus(player, messages.chat("camera.communications-down"))));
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
            if (!session.ventMap) {
                var inventory = player.getInventory();
                inventory.setItem(PREVIOUS_SLOT, null);
                inventory.setItem(NEXT_SLOT, null);
            }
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
        boolean mayReturn = room.state() == GameState.PLAYING || session.meetingMap && room.state() == GameState.MEETING;
        if (!session.returnToBody || !mayReturn || participant == null) {
            cleanPlayer(player, session);
            return;
        }

        // Leave the frozen, hidden player in place until a return teleport succeeds.
        Location destination = session.ventMap && room.ventManager().isVenting(id) ? room.ventManager().currentLocation(id)
                : session.failedReturns < 2 ? session.bodyLocation
                : participant.entrance().toLocation(session.bodyLocation.getWorld());
        session.moving = true;
        freeze.teleport(player, destination, success -> runOnPlayer(player, () -> {
            if (sessions.get(id) != session) {
                return;
            }
            session.moving = false;
            if (success || !session.returnToBody || room.state() == GameState.ENDING || room.state() == GameState.WAITING) {
                cleanPlayer(player, session);
            } else if (++session.failedReturns <= 2) {
                finishStop(player, session);
            } else if (participant.isDead()) {
                cleanPlayer(player, session);
            } else {
                session.failedReturns = 0;
                session.ending = false;
                session.continuations.clear();
                sendCameraStatus(player, messages.chat("camera.return-failed"));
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
        return session == null ? null : session.ventMap && room.ventManager().isVenting(id)
                ? room.ventManager().currentLocation(id) : session.bodyLocation.clone();
    }

    private void forgetViewer(UUID id) {
        for (Session session : sessions.values()) {
            if (session.label != null) session.label.viewers().remove(id);
        }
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
            sendCameraStatus(player, Component.empty());
        }
        if (!session.overview) updateGlow(view);
        refreshViewer(player);
    }

    private void cleanPlayer(Player player, Session session) {
        UUID id = player.getUniqueId();
        if (!sessions.remove(id, session)) {
            return;
        }
        removeBody(session);
        freeze.unfreeze(player);
        if (!session.ventMap) session.hotbar.restore(player.getInventory());
        player.setAllowFlight(session.allowFlight);
        player.setFlying(session.flying);
        player.setFlySpeed(session.flySpeed);
        player.setCollidable(session.collidable);
        player.setInvisible(session.invisible);
        PlayerGameState state = room.participant(id);
        if (state != null && !state.isDead() && !room.ventManager().isVenting(id)) {
            visibility.showToAllOnline(player);
        }
        if (session.ventMap && room.ventManager().isVenting(id) && room.state() == GameState.PLAYING) {
            freeze.freeze(player, player.getLocation());
        }
        if (session.meetingMap && room.state() == GameState.MEETING && state != null && !state.isDead()) {
            freeze.freeze(player, session.bodyLocation);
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
        if (session.label != null) entities.destroy(session.label);
        for (VirtualEntity beam : session.beacon) entities.destroy(beam);
        session.beacon.clear();
        for (VirtualEntity label : session.roomLabels) entities.destroy(label);
        session.roomLabels.clear();
        if (session.body == null) return;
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
        meetingPositions = Map.of();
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
            boolean watched = sessions.values().stream().anyMatch(session -> !session.overview && session.view == index);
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
        if (world == room.map().world()) {
            scheduler.runAtEntity(player, () -> {
                for (Session session : sessions.values()) {
                    if (session.label != null && Chunk.getChunkKey(session.bodyLocation) == chunk) {
                        if (!sent) session.label.destroyFor(player); else refreshBodyLabel(session);
                    }
                }
                Session own = sessions.get(player.getUniqueId());
                if (own != null && own.overview) {
                    for (VirtualEntity beam : own.beacon) {
                        if (Chunk.getChunkKey(beam.location()) == chunk) {
                            if (sent) beam.spawnFor(player); else beam.destroyFor(player);
                        }
                    }
                    for (VirtualEntity label : own.roomLabels) {
                        if (Chunk.getChunkKey(label.location()) == chunk) {
                            if (sent) label.spawnFor(player); else label.destroyFor(player);
                        }
                    }
                }
            });
        }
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
        int hidden = session == null || session.overview ? -1 : session.view;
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
