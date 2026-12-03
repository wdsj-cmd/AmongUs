package top.arcmc.amongus.task;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.packet.VirtualEntity;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每个玩家独立的任务点显示与点击判定。
 *
 * GLOW/BOTH：发包 ItemDisplay（发光可穿墙）；
 * 存活玩家始终有 Interaction 实体用于右键；
 * PARTICLE/BOTH 的粒子由 TaskGuide 发送。
 */
public final class TaskPointDisplay {
    private static final float INTERACTION_WIDTH = 1.5F;
    private static final float INTERACTION_HEIGHT = 2.85F;
    private static final double INTERACTION_Y_OFFSET = -0.5D;

    private record Visual(VirtualEntity display, VirtualEntity interaction, int clickId) {
    }

    private final GameRoom room;
    private final TaskManager manager;
    private final VirtualEntityManager entities;
    private final TaskClickRegistry clicks;
    private final Messages messages;
    private final PluginConfig config;

    private final Map<UUID, List<Visual>> visuals = new ConcurrentHashMap<>();

    public TaskPointDisplay(GameRoom room, TaskManager manager, VirtualEntityManager entities,
                            TaskClickRegistry clicks, Messages messages, PluginConfig config) {
        this.room = room;
        this.manager = manager;
        this.entities = entities;
        this.clicks = clicks;
        this.messages = messages;
        this.config = config;
    }

    public void refresh(PlayerGameState state) {
        UUID ownerId = state.playerId();
        clearFor(ownerId);
        if (room.state() == top.arcmc.amongus.game.GameState.MEETING
                || room.state() == top.arcmc.amongus.game.GameState.ENDING) {
            return;
        }
        boolean impostor = state.role().faction() == Faction.IMPOSTOR;
        if (impostor) {
            // 伪装者的假任务只显示发光点，不生成 Interaction，右键不会打开 GUI，不影响击杀。
            if (state.isDead()) {
                return;
            }
        } else if (state.isDead() && !room.activeSettings().deadTasks()) {
            return;
        }
        Player player = state.player();
        if (player == null) {
            return;
        }

        String mode = config.highlightMode();
        boolean glow = !room.sabotage().communicationsDown() && (mode.equals("GLOW") || mode.equals("BOTH"));
        // 死者开启任务时也需要 Interaction：自动模式走站桩读条，手动模式打开 GUI。
        boolean interactionNeeded = !impostor
                && (!state.isDead() || room.activeSettings().deadTasks());
        List<Visual> list = new ArrayList<>();

        for (AssignedTask task : manager.tasksOf(ownerId)) {
            if (task.completed()) {
                continue;
            }
            if (impostor != task.fake()) {
                continue;
            }
            TaskPoint point = task.currentPoint();
            Location location = point.location();
            if (location.getWorld() == null) {
                continue;
            }

            VirtualEntity display = null;
            if (glow) {
                display = entities.create(EntityTypes.ITEM_DISPLAY,
                        location.clone().add(0.0D, 0.55D, 0.0D),
                        displayMetadata(task, point, true));
                display.spawnFor(player);
            }

            VirtualEntity interaction = null;
            int clickId = -1;
            if (interactionNeeded) {
                interaction = createInteraction(location);
                clickId = interaction.entityId();
                clicks.register(clickId, new TaskClickRegistry.TaskClick(
                        ownerId, room, manager, task, point));
                interaction.spawnFor(player);
            }
            list.add(new Visual(display, interaction, clickId));
        }
        visuals.put(ownerId, list);
    }

    private List<EntityData<?>> displayMetadata(AssignedTask task, TaskPoint point, boolean glow) {
        ItemStack icon = new ItemStack(iconFor(task.task().id()));
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.displayName(Text.upright(Text.parse("<yellow>[" + point.area() + "] " + point.displayName())));
            icon.setItemMeta(meta);
        }
        return List.<EntityData<?>>of(
                new EntityData<>(0, EntityDataTypes.BYTE, (byte) (glow ? 0x40 : 0)),
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(0.8F, 0.8F, 0.8F)),
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(22, EntityDataTypes.INT, 0xFFD700),
                new EntityData<>(23, EntityDataTypes.ITEMSTACK, SpigotConversionUtil.fromBukkitItemStack(icon))
        );
    }

    private VirtualEntity createInteraction(Location location) {
        // Interaction 的坐标是命中框底部。向下延伸，让玩家从低处也能点到任务点。
        Location clickLocation = location.clone().add(0.0D, INTERACTION_Y_OFFSET, 0.0D);
        return entities.create(EntityTypes.INTERACTION, clickLocation, List.of(
                new EntityData<>(8, EntityDataTypes.FLOAT, INTERACTION_WIDTH),
                new EntityData<>(9, EntityDataTypes.FLOAT, INTERACTION_HEIGHT),
                new EntityData<>(10, EntityDataTypes.BOOLEAN, true)
        ));
    }

    static double interactionDistanceSquared(Location point, Location eye) {
        double halfWidth = INTERACTION_WIDTH / 2.0D;
        double bottom = point.getY() + INTERACTION_Y_OFFSET;
        double dx = Math.max(0, Math.abs(eye.getX() - point.getX()) - halfWidth);
        double dy = Math.max(0, Math.max(bottom - eye.getY(), eye.getY() - (bottom + INTERACTION_HEIGHT)));
        double dz = Math.max(0, Math.abs(eye.getZ() - point.getZ()) - halfWidth);
        return dx * dx + dy * dy + dz * dz;
    }

    private static Material iconFor(String type) {
        return switch (type) {
            case "password" -> Material.PAPER;
            case "wires" -> Material.REDSTONE;
            case "sequence" -> Material.TARGET;
            case "data_transfer" -> Material.COMPASS;
            case "swipe" -> Material.NAME_TAG;
            case "manifold" -> Material.LEVER;
            case "shields" -> Material.SHIELD;
            case "sample" -> Material.GLASS_BOTTLE;
            case "divert" -> Material.REDSTONE_TORCH;
            case "scan" -> Material.SPYGLASS;
            case "asteroid" -> Material.FIRE_CHARGE;
            case "heading" -> Material.COMPASS;
            case "course" -> Material.MAP;
            case "waste" -> Material.HOPPER;
            case "refuel" -> Material.BLAZE_POWDER;
            case "clean_vent" -> Material.BRUSH;
            default -> Material.BOOK;
        };
    }

    public void clearFor(UUID ownerId) {
        List<Visual> list = visuals.remove(ownerId);
        if (list == null) {
            return;
        }
        for (Visual visual : list) {
            if (visual.display() != null) {
                entities.destroy(visual.display());
            }
            if (visual.interaction() != null) {
                entities.destroy(visual.interaction());
            }
            if (visual.clickId() >= 0) {
                clicks.remove(visual.clickId());
            }
        }
    }

    public void refreshAll() {
        for (PlayerGameState state : room.participantStates()) {
            refresh(state);
        }
    }

    public void clearAll() {
        for (UUID owner : new ArrayList<>(visuals.keySet())) {
            clearFor(owner);
        }
        clicks.clearRoom(room);
    }
}
