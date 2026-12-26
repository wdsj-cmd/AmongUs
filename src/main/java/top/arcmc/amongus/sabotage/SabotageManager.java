package top.arcmc.amongus.sabotage;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.map.SabotageConfig;
import top.arcmc.amongus.map.SabotageConfig.Station;
import top.arcmc.amongus.packet.VirtualEntity;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.util.Keys;
import top.arcmc.amongus.util.Text;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import static top.arcmc.amongus.sabotage.SabotageState.Facility;
import static top.arcmc.amongus.sabotage.SabotageState.Incident;

public final class SabotageManager {
    public static final int HOTBAR_SLOT = 2;
    private static final double STATION_RANGE_SQUARED = 25.0D;

    private record Marker(int station, VirtualEntity icon, VirtualEntity click) {}

    private final GameRoom room;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final VirtualEntityManager entities;
    private final PluginConfig pluginConfig;
    private final SabotageConfig config;
    private final SabotageState state;
    private final SabotageDoors doors;
    private final Map<Facility, List<Station>> stations = new EnumMap<>(Facility.class);
    private final Map<Integer, Marker> markers = new HashMap<>();
    private final Map<UUID, SabotageMenu> menus = new HashMap<>();
    private final Set<UUID> darkened = new HashSet<>();
    private List<String> oxygenCodes = List.of();
    private TaskHandle timer;
    private volatile Map<String, Long> doorDeadlines = Map.of();
    private Component lastBoard;

    public SabotageManager(GameRoom room, Messages messages, SchedulerAdapter scheduler,
                           VirtualEntityManager entities, JavaPlugin plugin, PluginConfig pluginConfig) {
        this.room = room;
        this.messages = messages;
        this.scheduler = scheduler;
        this.entities = entities;
        this.pluginConfig = pluginConfig;
        this.config = room.map().sabotage();
        this.state = new SabotageState(config.facilityCooldownSeconds());
        this.doors = new SabotageDoors(room, scheduler, this, config.doors(), plugin);
        if (config.lights() != null) {
            stations.put(Facility.LIGHTS, List.of(config.lights()));
        }
        if (config.reactor() != null) {
            stations.put(Facility.REACTOR, config.reactor().stations());
        }
        if (config.oxygen() != null) {
            stations.put(Facility.OXYGEN, config.oxygen().stations());
        }
        if (config.communications() != null) {
            stations.put(Facility.COMMUNICATIONS, List.of(config.communications()));
        }
    }

    public synchronized boolean blocksEmergencyMeeting() {
        return state.blocksEmergencyMeeting();
    }

    public boolean communicationsDown() {
        Incident incident = state.incident();
        return incident != null && incident.facility() == Facility.COMMUNICATIONS;
    }

    public boolean lightsDown() {
        Incident incident = state.incident();
        return incident != null && incident.facility() == Facility.LIGHTS;
    }

    public synchronized String expiredWinMessage() {
        Incident incident = state.incident();
        return incident != null && incident.expired(System.currentTimeMillis())
                ? "sabotage.impostor-win-" + incident.facility().key() : null;
    }

    public synchronized Component sidebarLine() {
        return board(System.currentTimeMillis());
    }

    public record SidebarStatus(Component line, boolean communicationsDown) {}

    public synchronized SidebarStatus sidebarStatus() {
        return new SidebarStatus(board(System.currentTimeMillis()), communicationsDown());
    }

    public void giveMenuItem(Player player, PlayerGameState participant) {
        if (!config.enabled() || participant.isDead() || participant.role().faction() != Faction.IMPOSTOR) {
            if (isMenuItem(player.getInventory().getItem(HOTBAR_SLOT))) {
                player.getInventory().setItem(HOTBAR_SLOT, null);
            }
            return;
        }
        ItemStack item = new ItemStack(Material.REDSTONE_BLOCK);
        item.editMeta(meta -> {
            meta.displayName(Text.upright(messages.component("sabotage.item")));
            meta.lore(List.of(Text.upright(messages.component("sabotage.item-lore"))));
            meta.getPersistentDataContainer().set(Keys.SABOTAGE_MENU, PersistentDataType.BYTE, (byte) 1);
        });
        player.getInventory().setItem(HOTBAR_SLOT, item);
    }

    public static boolean isMenuItem(ItemStack item) {
        return item != null && item.getType() == Material.REDSTONE_BLOCK && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(Keys.SABOTAGE_MENU, PersistentDataType.BYTE);
    }

    public void openMenu(Player player) {
        if (!config.enabled() || !canOpen(player, true)) {
            return;
        }
        player.getInventory().setHeldItemSlot(GameRoom.EMPTY_HAND_SLOT);
        open(player, null, -1);
    }

    public synchronized boolean hasTerminal(int entityId) {
        return markers.containsKey(entityId);
    }

    public void interactTerminal(Player player, int entityId) {
        Incident incident;
        Marker marker;
        synchronized (this) {
            incident = state.incident();
            marker = markers.get(entityId);
        }
        if (incident != null && marker != null) {
            open(player, incident, marker.station());
        }
    }

    public boolean interactBlock(Player player, Block block) {
        Incident incident;
        synchronized (this) {
            incident = state.incident();
        }
        if (incident == null || !inWorld(player.getLocation(), block.getWorld())) {
            return false;
        }
        List<Station> points = stations.get(incident.facility());
        for (int index = 0; index < points.size(); index++) {
            var point = points.get(index).point();
            if (block.getX() == point.x() && block.getZ() == point.z()
                    && (block.getY() == point.y() || block.getY() == point.y() - 1)) {
                open(player, incident, index);
                return true;
            }
        }
        return false;
    }

    private void open(Player player, Incident incident, int index) {
        SabotageMenu menu;
        synchronized (this) {
            if (!canOpen(player, incident == null) || !isAvailable(incident)) {
                return;
            }
            if (incident != null && !atStation(player.getLocation(), incident.facility(), index)) {
                return;
            }
            SabotageMenu current = menus.get(player.getUniqueId());
            if (current != null && current.incidentId == (incident == null ? 0 : incident.id())
                    && current.station == index) {
                return;
            }
            if (incident != null && incident.facility() == Facility.OXYGEN
                    && oxygenDone(state.incident(), index)) {
                player.sendActionBar(messages.component("sabotage.oxygen-already"));
                return;
            }
            menu = new SabotageMenu(this, player, messages, incident, index);
            draw(menu);
        }
        // Opening this inventory first fires InventoryCloseEvent for any earlier session.
        if (player.openInventory(menu.inventory) == null) {
            return;
        }
        boolean accepted;
        synchronized (this) {
            accepted = canOpen(player, incident == null) && isAvailable(incident);
            if (accepted) {
                menus.put(menu.owner, menu);
                draw(menu);
            }
        }
        if (!accepted) {
            closeLater(player, menu);
        } else if (incident == null) {
            Sound sound = pluginConfig.sabotageMenuOpenSound();
            if (sound.volume() > 0) {
                player.playSound(sound, Sound.Emitter.self());
            }
        }
    }

    synchronized void click(Player player, SabotageMenu menu, int slot) {
        if (menus.get(menu.owner) != menu || !canOpen(player, menu.facility == null)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (menu.facility == null) {
            sabotage(player, slot, now);
            return;
        }
        Incident incident = state.incident();
        if (incident == null || incident.id() != menu.incidentId || incident.expired(now)
                || !atStation(player.getLocation(), menu.facility, menu.station)) {
            close(menu);
            closeLater(player, menu);
            return;
        }
        switch (menu.facility) {
            case LIGHTS -> {
                int index = slot - SabotageMenu.FIRST_SWITCH;
                if (index >= 0 && index < 5) {
                    if (state.flipLight(menu.incidentId, index, now)) {
                        repaired(menu.facility);
                    } else {
                        refreshMenus();
                    }
                }
            }
            case REACTOR -> {
                if (slot == SabotageMenu.ACTION) {
                    UUID other = state.reactorHolder(1 - menu.station);
                    if (other != null && !living(other)) {
                        state.releaseReactor(menu.incidentId, other);
                    }
                    switch (state.pressReactor(menu.incidentId, menu.station, menu.owner, now)) {
                        case REPAIRED -> repaired(menu.facility);
                        case WAITING -> refreshMenus();
                        case OCCUPIED -> player.sendActionBar(messages.component("sabotage.gui.reactor-occupied"));
                        case INVALID -> { }
                    }
                }
            }
            case OXYGEN -> enterOxygen(player, menu, slot, now);
            case COMMUNICATIONS -> tuneCommunications(player, menu, slot, now);
        }
    }

    private void tuneCommunications(Player player, SabotageMenu menu, int slot, long now) {
        if (slot == SabotageMenu.COMMUNICATIONS_SYNC) {
            if (state.repairCommunications(menu.incidentId, now)) {
                repaired(menu.facility);
            } else {
                player.sendActionBar(messages.component("sabotage.gui.communications-incomplete"));
            }
            return;
        }
        var control = SabotageMenu.tuningControl(slot);
        if (control != null && state.tuneCommunications(menu.incidentId, control.channel(), control.step())) {
            refreshMenus();
        }
    }

    private void sabotage(Player player, int slot, long now) {
        if (slot < Facility.values().length) {
            Facility facility = Facility.values()[slot];
            if (!stations.containsKey(facility)) {
                return;
            }
            int seconds = switch (facility) {
                case REACTOR -> config.reactor().seconds();
                case OXYGEN -> config.oxygen().seconds();
                default -> 0;
            };
            int mask = facility == Facility.LIGHTS ? ThreadLocalRandom.current().nextInt(SabotageState.ALL_LIGHTS) : 0;
            if (state.start(facility, now, seconds, mask) == null) {
                var status = state.facilityStatus(now);
                player.sendActionBar(messages.component(status.availability().messageKey(), "seconds", status.seconds()));
                return;
            }
            if (facility == Facility.OXYGEN) {
                oxygenCodes = List.of(generateCode(), generateCode());
            }
            createMarkers(facility);
            room.broadcastParticipants(messages.chat("sabotage.started." + facility.key(), "places", places(facility)));
            playEmergencyAlert();
            if (facility == Facility.COMMUNICATIONS) {
                room.guardians().onCommunicationsDown();
                room.cameraManager().onCommunicationsDown();
            }
            syncLights();
            updateBoard(facility == Facility.COMMUNICATIONS);
        } else {
            int index = slot - SabotageMenu.FIRST_DOOR;
            if (index < 0 || index >= config.doors().size()) {
                return;
            }
            var door = config.doors().get(index);
            var status = state.closeDoor(door.id(), now, door.seconds(), door.cooldownSeconds());
            if (status.availability() != SabotageState.DoorAvailability.READY) {
                player.sendActionBar(messages.component(status.availability().messageKey(), "seconds", status.seconds()));
                return;
            }
            doorDeadlines = state.closedDoors();
            doors.showDoor(door.id());
            playDoorCloseSound(door);
            updateBoard(false);
        }
        refreshMenus();
        ensureTimer();
    }

    private void playDoorCloseSound(SabotageConfig.Door door) {
        var sound = config.doorCloseSound();
        if (sound.volume() == 0.0F) {
            return;
        }
        World world = room.map().world();
        if (world == null) {
            return;
        }
        long closesUntil = doorDeadlines.getOrDefault(door.id(), 0L);
        for (var bounds : door.regions()) {
            var center = new Location(world, bounds.centerX(), bounds.minY() + bounds.height() / 2.0D, bounds.centerZ());
            scheduler.runAtRegion(center, () -> {
                if (doorDeadlines.getOrDefault(door.id(), 0L) == closesUntil && isDoorClosed(door.id())) {
                    world.playSound(center, sound.id().toString(), SoundCategory.BLOCKS, sound.volume(), 1.0F);
                }
            });
        }
    }

    private void playEmergencyAlert() {
        var alert = config.emergencySound();
        if (alert.volume() == 0.0F) {
            return;
        }
        for (PlayerGameState participant : room.participantStates()) {
            Player player = participant.player();
            if (player == null || participant.isOffline()) {
                continue;
            }
            scheduler.runAtEntity(player, () -> {
                if (player.isOnline() && room.participant(participant.playerId()) == participant) {
                    player.playSound(player.getLocation(), alert.id().toString(),
                            SoundCategory.HOSTILE, alert.volume(), 1.0F);
                }
            });
        }
    }

    private void enterOxygen(Player player, SabotageMenu menu, int slot, long now) {
        if (oxygenDone(state.incident(), menu.station)) {
            return;
        }
        if (slot == SabotageMenu.PASSWORD_CLEAR) {
            menu.typed = "";
            draw(menu);
            return;
        }
        int digit = SabotageMenu.digit(slot);
        if (digit < 0) {
            return;
        }
        menu.typed += digit;
        if (menu.typed.length() < 4) {
            draw(menu);
            return;
        }
        boolean correct = menu.typed.equals(oxygenCodes.get(menu.station));
        menu.typed = "";
        if (!correct) {
            player.sendActionBar(messages.component("sabotage.oxygen-wrong"));
            draw(menu);
        } else if (state.confirmOxygen(menu.incidentId, menu.station, now)) {
            repaired(Facility.OXYGEN);
        } else {
            room.broadcastParticipants(messages.chat("sabotage.oxygen-one",
                    "station", stations.get(Facility.OXYGEN).get(menu.station).name()));
            closeRepairs(other -> other.station == menu.station);
            updateBoard(false);
        }
    }

    private void repaired(Facility facility) {
        destroyMarkers();
        oxygenCodes = List.of();
        closeRepairs(menu -> true);
        room.broadcastParticipants(messages.chat("sabotage.repaired",
                "facility", messages.text("sabotage.label." + facility.key())));
        syncLights();
        updateBoard(facility == Facility.COMMUNICATIONS);
        refreshMenus();
    }

    private void createMarkers(Facility facility) {
        World world = room.map().world();
        if (world == null) {
            return;
        }
        List<Station> points = stations.get(facility);
        for (int index = 0; index < points.size(); index++) {
            Station station = points.get(index);
            Location base = station.point().center(world).subtract(0.0D, 0.4D, 0.0D);
            ItemStack item = new ItemStack(SabotageMenu.icon(facility));
            VirtualEntity icon = entities.create(EntityTypes.ITEM_DISPLAY, base.clone().add(0.0D, 0.75D, 0.0D),
                    List.of(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x40),
                            new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(0.7F, 0.7F, 0.7F)),
                            new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                            new EntityData<>(22, EntityDataTypes.INT, 0xFF5533),
                            new EntityData<>(23, EntityDataTypes.ITEMSTACK,
                                    SpigotConversionUtil.fromBukkitItemStack(item))));
            VirtualEntity interaction = entities.create(EntityTypes.INTERACTION, base,
                    List.of(new EntityData<>(8, EntityDataTypes.FLOAT, 1.05F),
                            new EntityData<>(9, EntityDataTypes.FLOAT, 1.5F),
                            new EntityData<>(10, EntityDataTypes.BOOLEAN, false)));
            markers.put(interaction.entityId(), new Marker(index, icon, interaction));
        }
        for (PlayerGameState participant : room.participantStates()) {
            Player player = participant.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> syncMarkers(player, null));
            }
        }
    }

    private void destroyMarkers() {
        for (Marker marker : markers.values()) {
            entities.destroy(marker.click());
            entities.destroy(marker.icon());
        }
        markers.clear();
    }

    private synchronized void syncMarkers(Player player, Long chunk) {
        if (room.state() != GameState.PLAYING || !living(player.getUniqueId())
                || !room.map().worldName().equals(player.getWorld().getName())) {
            return;
        }
        Incident incident = state.incident();
        if (incident == null) {
            return;
        }
        for (Marker marker : markers.values()) {
            long stationChunk = stations.get(incident.facility()).get(marker.station()).point().chunkKey();
            if ((chunk == null || stationChunk == chunk) && player.isChunkSent(stationChunk)) {
                marker.icon().spawnFor(player);
                marker.click().spawnFor(player);
            }
        }
    }

    public void onChunkSent(Player player, long chunk) {
        if (!config.enabled()) {
            return;
        }
        scheduler.runAtEntity(player, () -> {
            if (room.isInMatch(player.getUniqueId())) {
                doors.showChunk(player, chunk);
                syncMarkers(player, chunk);
            }
        });
    }

    public synchronized void onChunkUnsent(Player player, long chunk) {
        Incident incident = state.incident();
        if (incident == null) {
            return;
        }
        for (Marker marker : markers.values()) {
            if (stations.get(incident.facility()).get(marker.station()).point().chunkKey() == chunk) {
                marker.icon().destroyFor(player);
                marker.click().destroyFor(player);
            }
        }
    }

    public boolean onMove(Player player, Location from, Location to, boolean teleport) {
        if (!config.enabled()) {
            return false;
        }
        if (teleport) {
            doors.trackViewer(player, to.getWorld());
        }
        boolean blocked = !teleport && living(player.getUniqueId()) && doors.blocks(player, from, to);
        synchronized (this) {
            SabotageMenu menu = menus.get(player.getUniqueId());
            if (!blocked && menu != null && menu.facility != null && !atStation(to, menu.facility, menu.station)) {
                close(menu);
                closeLater(player, menu);
            }
        }
        return blocked;
    }

    public synchronized void onRoundStart(long now) {
        if (stations.isEmpty()) {
            return;
        }
        state.startFacilityCooldown(now);
        if (state.hasTimers()) {
            ensureTimer();
        }
    }

    public synchronized void onMeetingStart(boolean bodyReport) {
        if (bodyReport && state.cancelForBodyReport(System.currentTimeMillis())) {
            oxygenCodes = List.of();
        }
        closeRepairs(menu -> true);
        destroyMarkers();
        openAllDoors();
        if (state.incident() == null && !state.hasTimers()) {
            stopTimer();
        }
        updateBoard(false);
    }

    public synchronized void onMeetingEnd() {
        Incident incident = state.incident();
        if (incident != null && !incident.expired(System.currentTimeMillis())) {
            createMarkers(incident.facility());
        }
    }

    public synchronized void onPlayerUnavailable(Player player) {
        if (player == null) {
            return;
        }
        SabotageMenu menu = menus.get(player.getUniqueId());
        if (menu != null) {
            close(menu);
            closeLater(player, menu);
        }
        for (Marker marker : markers.values()) {
            marker.icon().destroyFor(player);
            marker.click().destroyFor(player);
        }
        if (scheduler.isOwnedByCurrentRegion(player)) {
            syncLights(player);
        } else {
            scheduler.runAtEntity(player, () -> syncLights(player));
        }
        PlayerGameState participant = room.participant(player.getUniqueId());
        if (participant == null || participant.isOffline()) {
            doors.forgetViewer(player);
        }
        if (participant == null) {
            doors.restore(closedDoorIds(), List.of(player));
        }
    }

    public synchronized void onPlayerReconnect(Player player) {
        syncLights(player);
        if (!closedDoorIds().isEmpty()) {
            for (long chunk : player.getSentChunkKeys()) {
                doors.showChunk(player, chunk);
            }
        }
        syncMarkers(player, null);
    }

    public synchronized void onRoleChange(Player player) {
        SabotageMenu menu = menus.get(player.getUniqueId());
        if (menu != null && menu.facility == null && !canOpen(player, true)) {
            close(menu);
            closeLater(player, menu);
        }
        syncLights(player);
    }

    public synchronized void clear() {
        if (!config.enabled()) {
            return;
        }
        stopTimer();
        openAllDoors();
        state.clear();
        destroyMarkers();
        oxygenCodes = List.of();
        menus.clear();
        lastBoard = null;
        darkened.clear(); // GameRoom clears potion effects while restoring all player snapshots.
        doors.clearViewers();
    }

    private void syncLights() {
        for (PlayerGameState participant : room.participantStates()) {
            Player player = participant.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> syncLights(player));
            }
        }
    }

    private synchronized void syncLights(Player player) {
        PlayerGameState participant = room.participant(player.getUniqueId());
        Incident incident = state.incident();
        boolean lightsOut = incident != null && incident.facility() == Facility.LIGHTS
                && participant != null && !participant.isDead() && !participant.isOffline()
                && participant.role().faction() == Faction.CREWMATE;
        if (lightsOut) {
            darkened.add(player.getUniqueId());
            applyDarkness(player, PotionEffectType.DARKNESS);
            applyDarkness(player, PotionEffectType.BLINDNESS);
        } else if (darkened.remove(player.getUniqueId())) {
            player.removePotionEffect(PotionEffectType.DARKNESS);
            player.removePotionEffect(PotionEffectType.BLINDNESS);
        }
    }

    private static void applyDarkness(Player player, PotionEffectType type) {
        PotionEffect effect = player.getPotionEffect(type);
        if (effect == null || !effect.isInfinite()) {
            player.addPotionEffect(new PotionEffect(type, PotionEffect.INFINITE_DURATION, 0, false, false, false));
        }
    }

    boolean isDoorClosed(String id) {
        return doorDeadlines.getOrDefault(id, 0L) > System.currentTimeMillis();
    }

    List<String> closedDoorIds() {
        if (doorDeadlines.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        return doorDeadlines.entrySet().stream()
                .filter(entry -> entry.getValue() > now).map(Map.Entry::getKey).toList();
    }

    public boolean shouldMaskDoorUpdates(UUID viewer) {
        return !doorDeadlines.isEmpty() && doors.tracksViewer(viewer);
    }

    public Integer doorOverlayBlockId(int x, int y, int z) {
        return doors.overlayBlockId(x, y, z);
    }

    public boolean blocksDoorSight(org.bukkit.util.Vector start, org.bukkit.util.Vector direction, double distance) {
        return doors.blocksSight(start, direction, distance);
    }

    private void openAllDoors() {
        List<String> opened = state.openAllDoors(System.currentTimeMillis());
        doorDeadlines = Map.of();
        doors.restore(opened);
    }

    private void ensureTimer() {
        if (timer == null) {
            timer = scheduler.runGlobalTimer(this::tick, 1L, 10L);
        }
    }

    private void stopTimer() {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
    }

    private void tick() {
        boolean expired;
        synchronized (this) {
            long now = System.currentTimeMillis();
            boolean hadTimers = state.hasTimers();
            state.expireFacilityCooldown(now);
            List<String> opened = state.expireDoors(now);
            if (!opened.isEmpty()) {
                doorDeadlines = state.closedDoors();
                doors.restore(opened);
            }
            if (hadTimers) {
                refreshMenus(true);
            }
            updateBoard(false);
            Incident incident = state.incident();
            expired = incident != null && incident.expired(now);
            if (incident == null && !state.hasTimers()) {
                stopTimer();
            }
        }
        if (expired) {
            room.winBySabotage();
        }
    }

    private Component board(long now) {
        Incident incident = state.incident();
        if (incident != null) {
            return messages.component("sabotage.sidebar." + incident.facility().key(),
                    "seconds", incident.secondsLeft(now),
                    "done", Integer.bitCount(incident.oxygenMask()));
        }
        Map<String, Long> closed = state.closedDoors();
        if (!closed.isEmpty()) {
            long firstDeadline = closed.values().stream().mapToLong(Long::longValue).min().orElseThrow();
            return messages.component("sabotage.sidebar.doors", "count", closed.size(),
                    "seconds", Math.max(0L, (firstDeadline - now + 999L) / 1000L));
        }
        return null;
    }

    private void updateBoard(boolean guidesChanged) {
        Component board = board(System.currentTimeMillis());
        if (guidesChanged || !Objects.equals(lastBoard, board)) {
            lastBoard = board;
            if (room.taskManager() != null) {
                room.taskManager().onSabotageChanged(guidesChanged);
            }
        }
    }

    private String places(Facility facility) {
        return stations.get(facility).stream().map(station -> {
            var p = station.point();
            return station.name() + " [" + p.x() + ", " + p.y() + ", " + p.z() + "]";
        }).collect(Collectors.joining("、"));
    }

    private boolean isAvailable(Incident expected) {
        if (expected == null) {
            return true;
        }
        Incident current = state.incident();
        return current != null && current.id() == expected.id() && !current.expired(System.currentTimeMillis());
    }

    private boolean canOpen(Player player, boolean impostorOnly) {
        PlayerGameState participant = room.participant(player.getUniqueId());
        return room.state() == GameState.PLAYING && participant != null
                && !participant.isDead() && !participant.isOffline() && !room.ventManager().isVenting(player)
                && room.map().worldName().equals(player.getWorld().getName())
                && (!impostorOnly || participant.role().faction() == Faction.IMPOSTOR
                    && !room.shapeshifters().locked(player.getUniqueId()));
    }

    private boolean living(UUID id) {
        PlayerGameState participant = room.participant(id);
        return participant != null && !participant.isDead() && !participant.isOffline();
    }

    private boolean inWorld(Location location, World world) {
        return world != null && location.getWorld() == world && room.map().worldName().equals(world.getName());
    }

    private boolean atStation(Location location, Facility facility, int index) {
        World world = room.map().world();
        return inWorld(location, world) && location.distanceSquared(stations.get(facility).get(index).point().center(world))
                <= STATION_RANGE_SQUARED;
    }

    private static boolean oxygenDone(Incident incident, int index) {
        return (incident.oxygenMask() & (1 << index)) != 0;
    }

    private static String generateCode() {
        return String.format(Locale.ROOT, "%04d", ThreadLocalRandom.current().nextInt(10000));
    }

    synchronized void close(SabotageMenu menu) {
        if (menus.remove(menu.owner, menu) && menu.facility == Facility.REACTOR) {
            state.releaseReactor(menu.incidentId, menu.owner);
            refreshMenus();
        }
    }

    private void closeRepairs(java.util.function.Predicate<SabotageMenu> shouldClose) {
        for (SabotageMenu menu : List.copyOf(menus.values())) {
            if (menu.facility == null || !shouldClose.test(menu)) {
                continue;
            }
            menus.remove(menu.owner, menu);
            Player player = org.bukkit.Bukkit.getPlayer(menu.owner);
            if (player != null) {
                closeLater(player, menu);
            }
        }
    }

    private void closeLater(Player player, SabotageMenu menu) {
        scheduler.runAtEntity(player, () -> {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder
                    && holder.payload() == menu) {
                player.closeInventory();
            }
        });
    }

    private void refreshMenus() {
        refreshMenus(false);
    }

    private void refreshMenus(boolean actionsOnly) {
        for (SabotageMenu menu : menus.values()) {
            if (actionsOnly && menu.facility != null) {
                continue;
            }
            scheduler.runAtEntity(menu.viewer, () -> {
                synchronized (this) {
                    if (menu.viewer.isOnline() && menus.get(menu.owner) == menu) {
                        draw(menu);
                    }
                }
            });
        }
    }

    private void draw(SabotageMenu menu) {
        Incident incident = state.incident();
        if (menu.facility == null) {
            long now = System.currentTimeMillis();
            menu.drawActions(messages, List.copyOf(stations.keySet()), config.doors(), state.facilityStatus(now),
                    id -> state.doorStatus(id, now));
        } else if (incident != null && incident.id() == menu.incidentId) {
            menu.drawRepair(messages, incident, menu.facility == Facility.OXYGEN ? oxygenCodes.get(menu.station) : "",
                    menu.facility == Facility.REACTOR ? state.reactorHolder(menu.station) : null,
                    state.communications());
        }
    }
}
