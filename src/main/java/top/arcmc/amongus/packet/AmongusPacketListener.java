package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPluginMessage;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.map.CameraConfig;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.task.TaskClickRegistry;

import top.arcmc.amongus.util.Keys;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 入站包监听。
 *
 * 目前处理尸体右键报告（Interaction 虚拟实体）；
 * 阶段 5 会在这里加入任务点右键。
 *
 * 注意：netty 线程上只做映射查找，随后切玩家实体调度器。
 */
public final class AmongusPacketListener implements PacketListener {

    // 小地图/雷达类自定义通道：对局中拒绝把玩家位置等信息发给客户端模组。
    private static final String[] MINIMAP_CHANNELS = {
            "xaero", "journeymap", "voxelmap", "minimap", "radar",
            "bluemap", "squaremap", "dynmap"
    };

    private final CorpseManager corpses;
    private final TaskClickRegistry taskClicks;
    private final top.arcmc.amongus.vent.VentClickRegistry ventClicks;
    private final GameManager games;
    private final SchedulerAdapter scheduler;
    private final EntityRangeGuard rangeGuard;

    public AmongusPacketListener(CorpseManager corpses, TaskClickRegistry taskClicks,
                                 top.arcmc.amongus.vent.VentClickRegistry ventClicks,
                                 GameManager games,
                                 SchedulerAdapter scheduler,
                                 EntityRangeGuard rangeGuard) {
        this.corpses = corpses;
        this.taskClicks = taskClicks;
        this.ventClicks = ventClicks;
        this.games = games;
        this.scheduler = scheduler;
        this.rangeGuard = rangeGuard;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        rangeGuard.filter(event);
        if (event.isCancelled()) {
            return;
        }
        if (event.getPacketType() == PacketType.Play.Server.PLAYER_INFO_UPDATE) {
            preserveTabColors(event);
            return;
        }
        if (event.getPacketType() == PacketType.Play.Server.SPAWN_ENTITY) {
            applyShift(event);
            return;
        }
        if (event.getPacketType() == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            hidePrivateHandItems(event);
            return;
        }
        if (event.getPacketType() == PacketType.Play.Server.ENTITY_METADATA) {
            preserveKillOutline(event);
            return;
        }
        if (event.getPacketType() == PacketType.Play.Server.BLOCK_CHANGE
                || event.getPacketType() == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
            preserveDoorOverlay(event);
            return;
        }
        if (event.getPacketType() != PacketType.Play.Server.PLUGIN_MESSAGE) {
            return;
        }
        User user = event.getUser();
        if (user == null) {
            return;
        }
        Player player = Bukkit.getPlayer(user.getUUID());
        if (player == null || !games.isInMatch(player.getUniqueId())) {
            return;
        }
        String channel = new WrapperPlayServerPluginMessage(event).getChannelName();
        if (channel == null) {
            return;
        }
        String lower = channel.toLowerCase(Locale.ROOT);
        for (String keyword : MINIMAP_CHANNELS) {
            if (lower.contains(keyword)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    private void preserveTabColors(PacketSendEvent event) {
        var packet = new WrapperPlayServerPlayerInfoUpdate(event);
        if (!packet.getActions().contains(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME)) return;
        var entries = new ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>();
        boolean changed = false;
        for (var entry : packet.getEntries()) {
            GameRoom room = games.gameOf(entry.getProfileId());
            var name = room == null ? entry.getDisplayName() : room.tabListName(entry.getProfileId(), entry.getDisplayName());
            var copy = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(entry);
            copy.setDisplayName(name);
            entries.add(copy);
            changed |= !java.util.Objects.equals(name, entry.getDisplayName());
        }
        if (changed) { packet.setEntries(entries); event.markForReEncode(true); }
    }

    private void preserveDoorOverlay(PacketSendEvent event) {
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        GameRoom room = games.gameOf(user.getUUID());
        if (room == null || !room.sabotage().shouldMaskDoorUpdates(user.getUUID())) {
            return;
        }
        var sabotage = room.sabotage();
        if (event.getPacketType() == PacketType.Play.Server.BLOCK_CHANGE) {
            var packet = new WrapperPlayServerBlockChange(event);
            var pos = packet.getBlockPosition();
            Integer blockId = sabotage.doorOverlayBlockId(pos.getX(), pos.getY(), pos.getZ());
            if (blockId != null && blockId != packet.getBlockId()) {
                packet.setBlockID(blockId);
                event.markForReEncode(true);
            }
            return;
        }
        var packet = new WrapperPlayServerMultiBlockChange(event);
        boolean changed = false;
        for (var block : packet.getBlocks()) {
            Integer blockId = sabotage.doorOverlayBlockId(block.getX(), block.getY(), block.getZ());
            if (blockId != null && blockId != block.getBlockId()) {
                block.setBlockId(blockId);
                changed = true;
            }
        }
        if (changed) {
            event.markForReEncode(true);
        }
    }

    private void applyShift(PacketSendEvent event) {
        User viewer = event.getUser();
        if (viewer == null || viewer.getUUID() == null) return;
        GameRoom room = games.gameOf(viewer.getUUID());
        if (room == null || !room.shapeshifters().hasShifts()) return;
        var spawn = new WrapperPlayServerSpawnEntity(event);
        if (!EntityTypes.PLAYER.equals(spawn.getEntityType())) return;
        ShiftAppearance skin = room.shapeshifters().appearanceForEntity(spawn.getEntityId());
        if (skin != null && skin.apply(viewer, spawn)) event.markForReEncode(true);
    }

    private void hidePrivateHandItems(PacketSendEvent event) {
        User user = event.getUser();
        if (user == null) {
            return;
        }
        var wrapper = new WrapperPlayServerEntityEquipment(event);
        List<Equipment> original = wrapper.getEquipment();
        List<Equipment> masked = maskPrivateHandItems(user.getEntityId(), wrapper.getEntityId(), original);
        if (user.getEntityId() != wrapper.getEntityId() && user.getUUID() != null) {
            GameRoom room = games.gameOf(user.getUUID());
            ShiftAppearance skin = room == null ? null : room.shapeshifters().appearanceForEntity(wrapper.getEntityId());
            if (skin != null) {
                masked = new ArrayList<>(masked);
                for (int i = 0; i < masked.size(); i++) {
                    Equipment piece = masked.get(i);
                    if (piece.getSlot() == EquipmentSlot.HELMET) masked.set(i, skin.helmetPacket());
                    if ((piece.getSlot() == EquipmentSlot.MAIN_HAND || piece.getSlot() == EquipmentSlot.OFF_HAND)
                            && piece.getItem().getType().getName().getKey().endsWith("_dye")) {
                        masked.set(i, new Equipment(piece.getSlot(), ItemStack.EMPTY));
                    }
                }
            }
        }
        if (masked != original) {
            wrapper.setEquipment(masked);
            event.markForReEncode(true);
        }
    }

    private static List<Equipment> maskPrivateHandItems(int viewerId, int entityId, List<Equipment> original) {
        if (viewerId == entityId) {
            return original;
        }
        List<Equipment> masked = null;
        for (int i = 0; i < original.size(); i++) {
            Equipment equipment = original.get(i);
            if (equipment.getSlot() != EquipmentSlot.MAIN_HAND && equipment.getSlot() != EquipmentSlot.OFF_HAND) {
                continue;
            }
            ItemStack item = equipment.getItem();
            if (item.isEmpty()) {
                continue;
            }
            String key;
            if (item.getType().equals(ItemTypes.REDSTONE_BLOCK)) {
                key = Keys.SABOTAGE_MENU.toString();
            } else if (item.getType().equals(ItemTypes.BONE)) {
                key = Keys.KILL_BONE.toString();
            } else if (item.getType().equals(ItemTypes.ECHO_SHARD)) {
                key = Keys.SHAPESHIFT.toString();
            } else {
                continue;
            }
            NBTCompound custom = item.getComponent(ComponentTypes.CUSTOM_DATA).orElse(null);
            NBTCompound data = custom == null ? null : custom.getCompoundTagOrNull("PublicBukkitValues");
            if (data != null && data.contains(key)) {
                if (masked == null) {
                    masked = new ArrayList<>(original);
                }
                masked.set(i, new Equipment(equipment.getSlot(), ItemStack.EMPTY));
            }
        }
        return masked == null ? original : masked;
    }

    private void preserveKillOutline(PacketSendEvent event) {
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        UUID viewerId = user.getUUID();
        GameRoom room = games.gameOf(viewerId);
        if (room == null || !room.killPreview().hasOutline(viewerId)) {
            return;
        }
        var packet = new WrapperPlayServerEntityMetadata(event);
        if (room.killPreview().applyOutline(viewerId, packet)) {
            event.markForReEncode(true);
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        var type = event.getPacketType();
        boolean rotation = type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION;
        if (!rotation && type != PacketType.Play.Client.PLAYER_ABILITIES
                && type != PacketType.Play.Client.ATTACK && type != PacketType.Play.Client.INTERACT_ENTITY) {
            return;
        }
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        UUID playerId = user.getUUID();
        GameRoom playerRoom = games.gameOf(playerId);
        if (playerRoom == null) {
            return;
        }

        var cameras = playerRoom.cameraManager();
        boolean watching = cameras.isWatching(playerId);
        if (rotation) {
            CameraConfig.Camera view = cameras.lockedView(playerId);
            if (view != null) {
                var movement = new WrapperPlayClientPlayerFlying(event);
                if (applyLockedRotation(movement, view)) {
                    event.markForReEncode(true);
                    PacketSender.send(user, new WrapperPlayServerPlayerRotation(view.yaw(), view.pitch()));
                }
            }
            return;
        }
        if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
            if (watching) {
                event.setCancelled(true);
                Player player = Bukkit.getPlayer(playerId);
                if (player != null) {
                    scheduler.runAtEntity(player, () -> cameras.refreshFlightLock(player));
                }
            }
            return;
        }
        if (type == PacketType.Play.Client.ATTACK) {
            if (blocksEntityAction(watching, user.getEntityId(), new WrapperPlayClientAttack(event).getEntityId())) {
                event.setCancelled(true);
            }
            return;
        }
        WrapperPlayClientInteractEntity wrapper = new WrapperPlayClientInteractEntity(event);
        int entityId = wrapper.getEntityId();
        if (blocksEntityAction(watching, user.getEntityId(), entityId)) {
            event.setCancelled(true);
            return;
        }
        var action = wrapper.getAction();
        if (action != WrapperPlayClientInteractEntity.InteractAction.INTERACT
                && action != WrapperPlayClientInteractEntity.InteractAction.INTERACT_AT) {
            return;
        }
        if (entityId < 1_500_000_000) {
            return;
        }

        CorpseManager.Corpse corpse = corpses.byInteraction(entityId);
        TaskClickRegistry.TaskClick taskClick = corpse == null ? taskClicks.byEntityId(entityId) : null;
        top.arcmc.amongus.vent.VentClickRegistry.VentClick ventClick =
                corpse == null && taskClick == null ? ventClicks.byEntityId(entityId) : null;
        boolean cameraConsole = cameras.isConsole(entityId);
        boolean terminal = playerRoom.sabotage().hasTerminal(entityId);
        if (corpse == null && taskClick == null && ventClick == null && !cameraConsole && !terminal) {
            return;
        }
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return;
        }

        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline() || games.gameOf(playerId) != playerRoom || playerRoom.state() != GameState.PLAYING
                    || cameras.isWatching(playerId)) {
                return;
            }
            if (Keys.isShiftItem(player.getInventory().getItemInMainHand())) {
                playerRoom.shapeshifters().use(player);
                return;
            }
            if (playerRoom.tryReportTargetedCorpse(player) || corpse != null) return;
            if (ventClick != null) {
                if (ventClick.ownerId().equals(playerId) && ventClick.room() == playerRoom
                        && ventClicks.byEntityId(entityId) == ventClick) {
                    playerRoom.ventManager().enter(player, ventClick.ventId());
                }
            } else if (taskClick != null) {
                if (taskClick.ownerId().equals(playerId) && taskClick.room() == playerRoom
                        && taskClicks.byEntityId(entityId) == taskClick) {
                    taskClick.manager().interact(player, taskClick.task(), taskClick.point());
                }
            } else if (cameraConsole && cameras.isConsole(entityId)) {
                cameras.enter(player);
            } else if (terminal && playerRoom.sabotage().hasTerminal(entityId)) {
                playerRoom.sabotage().interactTerminal(player, entityId);
            }
        });
    }

    private static boolean blocksEntityAction(boolean watching, int senderEntityId, int targetEntityId) {
        // 26.3 handles attacks and right-clicks separately, and either can disconnect a player targeting itself.
        return watching || (senderEntityId > 0 && targetEntityId == senderEntityId);
    }

    private static boolean applyLockedRotation(WrapperPlayClientPlayerFlying movement, CameraConfig.Camera view) {
        var look = movement.getLocation();
        float yaw = look.getYaw();
        float pitch = look.getPitch();
        if (Float.isFinite(yaw) && Math.abs(Math.IEEEremainder((double) yaw - view.yaw(), 360.0D)) < 0.001D
                && Math.abs(pitch - view.pitch()) < 0.001F) {
            return false;
        }
        look.setYaw(view.yaw());
        look.setPitch(view.pitch());
        return true;
    }
}
