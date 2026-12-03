package top.arcmc.amongus.sabotage;

import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.map.SabotageConfig.BlockPoint;
import top.arcmc.amongus.map.SabotageConfig.Door;
import top.arcmc.amongus.scheduler.SchedulerAdapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class SabotageDoors {
    private record Section(long chunk, Map<Position, BlockData> fake) {}
    private record DoorView(List<BoundingBox> volumes, List<Section> sections) {}
    private record Overlay(String door, int blockId) {}

    private final GameRoom room;
    private final SchedulerAdapter scheduler;
    private final SabotageManager manager;
    private final Map<String, DoorView> views = new LinkedHashMap<>();
    private final Map<BlockPoint, Overlay> overlays = new LinkedHashMap<>();
    private final Set<UUID> viewersInWorld = ConcurrentHashMap.newKeySet();
    private final JavaPlugin plugin;

    SabotageDoors(GameRoom room, SchedulerAdapter scheduler, SabotageManager manager, List<Door> doors,
                   JavaPlugin plugin) {
        this.room = room;
        this.scheduler = scheduler;
        this.manager = manager;
        this.plugin = plugin;
        for (Door door : doors) {
            Map<Long, Map<Position, BlockData>> chunks = new LinkedHashMap<>();
            List<BoundingBox> volumes = new ArrayList<>();
            BlockData data = door.material().createBlockData();
            Overlay overlay = new Overlay(door.id(), SpigotConversionUtil.fromBukkitBlockData(data).getGlobalId());
            for (var bounds : door.regions()) {
                volumes.add(new BoundingBox(
                        bounds.minX(), bounds.minY(), bounds.minZ(),
                        bounds.maxX() + 1.0D, bounds.maxY() + 1.0D, bounds.maxZ() + 1.0D));
                for (int dx = 0; dx < bounds.width(); dx++) {
                    for (int dy = 0; dy < bounds.height(); dy++) {
                        for (int dz = 0; dz < bounds.depth(); dz++) {
                            BlockPoint point = new BlockPoint(bounds.minX() + dx, bounds.minY() + dy, bounds.minZ() + dz);
                            overlays.put(point, overlay);
                            chunks.computeIfAbsent(point.chunkKey(), ignored -> new LinkedHashMap<>())
                                    .put(Position.block(point.x(), point.y(), point.z()), data);
                        }
                    }
                }
            }
            List<Section> sections = chunks.entrySet().stream()
                    .map(entry -> new Section(entry.getKey(), Map.copyOf(entry.getValue())))
                    .toList();
            views.put(door.id(), new DoorView(List.copyOf(volumes), sections));
        }
    }

    void trackViewer(Player player, World world) {
        if (world != null && room.map().worldName().equals(world.getName())) {
            viewersInWorld.add(player.getUniqueId());
        } else {
            forgetViewer(player);
        }
    }

    void forgetViewer(Player player) {
        viewersInWorld.remove(player.getUniqueId());
    }

    void clearViewers() {
        viewersInWorld.clear();
    }

    boolean tracksViewer(UUID viewer) {
        return viewersInWorld.contains(viewer);
    }

    Integer overlayBlockId(int x, int y, int z) {
        Overlay overlay = overlays.get(new BlockPoint(x, y, z));
        if (overlay == null || !manager.isDoorClosed(overlay.door())) {
            return null;
        }
        return overlay.blockId();
    }

    void showDoor(String id) {
        for (Player player : viewers()) {
            scheduler.runAtEntity(player, () -> {
                if (room.isInMatch(player.getUniqueId()) && manager.isDoorClosed(id)) {
                    trackViewer(player, player.getWorld());
                    sendFake(player, views.get(id).sections(), null);
                }
            });
        }
    }

    void showChunk(Player player, long chunk) {
        trackViewer(player, player.getWorld());
        for (String id : manager.closedDoorIds()) {
            if (manager.isDoorClosed(id)) {
                sendFake(player, views.get(id).sections(), chunk);
            }
        }
    }

    private void sendFake(Player player, List<Section> sections, Long onlyChunk) {
        if (!inWorld(player)) {
            return;
        }
        for (Section section : sections) {
            if ((onlyChunk == null || section.chunk() == onlyChunk) && player.isChunkSent(section.chunk())) {
                player.sendMultiBlockChange(section.fake());
            }
        }
    }

    void restore(List<String> ids) {
        if (!ids.isEmpty()) {
            restore(ids, viewers());
        }
    }

    void restore(List<String> ids, List<Player> players) {
        boolean onPaperThread = !scheduler.isFolia() && Bukkit.isPrimaryThread();
        if (players.isEmpty() || !plugin.isEnabled() && !onPaperThread) {
            return;
        }
        World world = room.map().world();
        if (world == null) {
            return;
        }
        for (String id : ids) {
            for (Section section : views.get(id).sections()) {
                Position origin = section.fake().keySet().iterator().next();
                Location anchor = new Location(world, origin.blockX(), origin.blockY(), origin.blockZ());
                Runnable readSection = () -> {
                    if (!world.isChunkLoaded(anchor.getBlockX() >> 4, anchor.getBlockZ() >> 4)) {
                        return;
                    }
                    Map<Position, BlockData> real = new LinkedHashMap<>();
                    List<TileState> tiles = new ArrayList<>();
                    for (Position position : section.fake().keySet()) {
                        Block block = world.getBlockAt(position.blockX(), position.blockY(), position.blockZ());
                        real.put(position, block.getBlockData());
                        if (block.getState() instanceof TileState tile) {
                            tiles.add(tile);
                        }
                    }
                    for (Player player : players) {
                        Runnable sendRestore = () -> {
                            if (!inWorld(player) || !player.isChunkSent(section.chunk())) {
                                return;
                            }
                            if (room.isInMatch(player.getUniqueId()) && manager.isDoorClosed(id)) {
                                player.sendMultiBlockChange(section.fake());
                                return;
                            }
                            player.sendMultiBlockChange(real);
                            for (TileState tile : tiles) {
                                player.sendBlockUpdate(tile.getLocation(), tile);
                            }
                        };
                        if (onPaperThread) {
                            sendRestore.run();
                        } else {
                            scheduler.runAtEntity(player, sendRestore);
                        }
                    }
                };
                if (onPaperThread) {
                    readSection.run();
                } else {
                    scheduler.runAtRegion(anchor, readSection);
                }
            }
        }
    }

    boolean blocks(Player player, Location from, Location to) {
        if (!inWorld(player)) {
            return false;
        }
        List<String> closed = manager.closedDoorIds();
        if (closed.isEmpty()) {
            return false;
        }
        Vector start = from.toVector();
        Vector movement = to.toVector().subtract(start);
        double distance = movement.length();
        if (distance < 1e-6D) {
            return false;
        }
        // Expand the doorway by the player's dimensions and test the entire move.
        double halfWidth = Math.max(0, player.getWidth() / 2.0D - 1e-6D);
        double height = Math.max(0, player.getHeight() - 1e-6D);
        for (String id : closed) {
            for (BoundingBox doorway : views.get(id).volumes()) {
                BoundingBox volume = doorway.clone()
                        .expand(halfWidth, height, halfWidth, halfWidth, 0.0D, halfWidth);
                if (!volume.contains(start) && volume.rayTrace(start, movement, distance) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean blocksSight(Vector start, Vector direction, double distance) {
        for (String id : manager.closedDoorIds()) {
            for (BoundingBox doorway : views.get(id).volumes()) {
                if (doorway.rayTrace(start, direction, distance) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean inWorld(Player player) {
        return player.isOnline() && room.map().worldName().equals(player.getWorld().getName());
    }

    private List<Player> viewers() {
        return room.participantStates().stream().map(PlayerGameState::player).filter(java.util.Objects::nonNull).toList();
    }
}
