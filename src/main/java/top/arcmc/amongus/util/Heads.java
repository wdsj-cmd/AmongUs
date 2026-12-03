package top.arcmc.amongus.util;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;

/**
 * 玩家头颅物品。
 *
 * 测试服是离线模式；若服务端玩家档案没有皮肤纹理会显示默认皮肤，
 * 安装 SkinsRestorer 等皮肤插件后会使用其档案。
 */
public final class Heads {

    private Heads() {
    }

    public static ItemStack corpseHead(Player dead) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        if (!(item.getItemMeta() instanceof SkullMeta meta)) {
            return item;
        }
        try {
            PlayerProfile profile = dead.getPlayerProfile();
            if (profile != null) {
                meta.setOwnerProfile(profile);
            }
        } catch (RuntimeException ignored) {
            // 离线模式/无皮肤时忽略
        }
        meta.displayName(Text.upright(Text.parse("<red>尸体")));
        item.setItemMeta(meta);
        return item;
    }
}
