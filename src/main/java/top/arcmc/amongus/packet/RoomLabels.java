package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.scheduler.SchedulerAdapter;

import java.util.List;

/** Shows room labels to viewers of the configured chunk, without adding world entities. */
public final class RoomLabels implements Listener {
    private record Label(String world, long chunk, VirtualEntity display) {}

    private final VirtualEntityManager entities;
    private final SchedulerAdapter scheduler;
    private volatile List<Label> labels = List.of();

    public RoomLabels(VirtualEntityManager entities, SchedulerAdapter scheduler) {
        this.entities = entities;
        this.scheduler = scheduler;
    }

    public void refresh(List<AmongusMap> maps) {
        List<Label> previous = labels;
        labels = maps.stream().flatMap(map -> map.roomLabels().stream()).map(label -> {
            var position = label.location(null);
            float scale = label.scale();
            var display = entities.create(EntityTypes.TEXT_DISPLAY, position, List.of(
                    new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(scale, scale, scale)),
                    new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3), // Billboard.CENTER
                    new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, label.text())
            ));
            return new Label(label.worldName(), Chunk.getChunkKey(position), display);
        }).toList();
        previous.forEach(label -> entities.destroy(label.display()));
        if (!labels.isEmpty()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                scheduler.runAtEntity(player, () -> refreshViewer(player));
            }
        }
    }

    public void clear() {
        refresh(List.of());
    }

    @EventHandler
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        long chunk = event.getChunk().getChunkKey();
        String world = event.getWorld().getName();
        for (Label label : labels) {
            if (label.chunk() == chunk && label.world().equals(world)) {
                label.display().spawnFor(event.getPlayer());
            }
        }
    }

    @EventHandler
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        long chunk = event.getChunk().getChunkKey();
        String world = event.getWorld().getName();
        for (Label label : labels) {
            if (label.chunk() == chunk && label.world().equals(world)) {
                label.display().destroyFor(event.getPlayer());
            }
        }
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        refreshViewer(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        for (Label label : labels) {
            label.display().viewers().remove(event.getPlayer().getUniqueId());
        }
    }

    private void refreshViewer(Player player) {
        String world = player.getWorld().getName();
        for (Label label : labels) {
            if (label.world().equals(world) && player.isChunkSent(label.chunk())) {
                label.display().spawnFor(player);
            } else {
                label.display().destroyFor(player);
            }
        }
    }
}
