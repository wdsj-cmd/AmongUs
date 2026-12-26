package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import top.arcmc.amongus.game.GameRoom;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 每次变形独立一份外观。只替换实体生成包的档案，不修改真人的 UUID、Tab 或聊天签名。 */
public final class ShiftAppearance {
    private final int entityId;
    private final UserProfile profile;
    private final ResolvableProfile bodyProfile;
    private final int color;
    private final ItemStack helmet;
    private final com.github.retrooper.packetevents.protocol.item.ItemStack packetHelmet;
    private final Map<UUID, User> viewers = new HashMap<>();
    private boolean retired;

    public ShiftAppearance(int entityId, Player target, int color) {
        this.entityId = entityId;
        this.color = color;
        var source = target.getPlayerProfile();
        bodyProfile = ResolvableProfile.resolvableProfile(source);
        List<TextureProperty> textures = source.getProperties().stream()
                .filter(p -> "textures".equals(p.getName()))
                .map(p -> new TextureProperty(p.getName(), p.getValue(), p.getSignature())).toList();
        // 默认皮肤按 UUID 哈希挑选。用相同掩码异或两半，保留哈希且避免撞上本尊的实体 UUID。
        UUID id = target.getUniqueId();
        long salt = java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        UUID alias = new UUID(id.getMostSignificantBits() ^ salt, id.getLeastSignificantBits() ^ salt);
        profile = new UserProfile(alias, target.getName(), textures);
        helmet = GameRoom.colorHelmet(color);
        packetHelmet = SpigotConversionUtil.fromBukkitItemStack(helmet);
    }

    public int entityId() { return entityId; }
    public String name() { return profile.getName(); }
    public int color() { return color; }
    public ResolvableProfile bodyProfile() { return bodyProfile; }
    public ItemStack helmet() { return helmet.clone(); }
    public Equipment helmetPacket() { return new Equipment(EquipmentSlot.HELMET, packetHelmet); }

    WrapperPlayServerPlayerInfoUpdate unlistedProfile() {
        var info = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                profile, false, 0, GameMode.SURVIVAL, null, null);
        return new WrapperPlayServerPlayerInfoUpdate(EnumSet.of(
                WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED), List.of(info));
    }

    // 仅在通过视野检查的生成包前发送。重连后同一 UUID 会对应新的连接。
    synchronized boolean apply(User viewer, WrapperPlayServerSpawnEntity spawn) {
        if (retired || viewer.getEntityId() == entityId || spawn.getEntityId() != entityId) return false;
        if (viewers.get(viewer.getUUID()) != viewer) {
            viewer.sendPacketSilently(unlistedProfile());
            viewers.put(viewer.getUUID(), viewer);
        }
        spawn.setUUID(Optional.of(profile.getUUID()));
        return true;
    }

    public synchronized void forget(UUID id) {
        User viewer = viewers.remove(id);
        if (viewer != null) PacketSender.send(viewer, new WrapperPlayServerPlayerInfoRemove(profile.getUUID()));
    }

    public synchronized void retire() {
        retired = true;
        for (UUID viewer : List.copyOf(viewers.keySet())) forget(viewer);
    }
}
