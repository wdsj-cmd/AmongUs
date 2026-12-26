package top.arcmc.amongus.util;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * PersistentDataContainer 物品标记。
 *
 * 对局物品（石头按钮、骨头、任务物品）都用这些 key 标记，
 * 清理时按 key 删除，不会误删玩家自己的物品。
 */
public final class Keys {

    public static NamespacedKey MEETING_BUTTON;
    public static NamespacedKey KILL_BONE;
    public static NamespacedKey SHAPESHIFT;
    public static NamespacedKey SABOTAGE_MENU;
    public static NamespacedKey TASK_ITEM;
    public static NamespacedKey VENT_PREV;
    public static NamespacedKey VENT_NEXT;
    public static NamespacedKey VENT_EXIT;
    public static NamespacedKey CAMERA_CONTROL;
    public static NamespacedKey CAMERA_BODY_ROOM;
    public static NamespacedKey COLOR_MARKER;
    public static NamespacedKey MAP_VIEW;

    private Keys() {
    }

    public static boolean isKillBone(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(KILL_BONE, PersistentDataType.BYTE);
    }

    public static boolean isShiftItem(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(SHAPESHIFT, PersistentDataType.BYTE);
    }

    public static void init(Plugin plugin) {
        MEETING_BUTTON = new NamespacedKey(plugin, "meeting_button");
        KILL_BONE = new NamespacedKey(plugin, "kill_bone");
        SHAPESHIFT = new NamespacedKey(plugin, "shapeshift");
        SABOTAGE_MENU = new NamespacedKey(plugin, "sabotage_menu");
        TASK_ITEM = new NamespacedKey(plugin, "task_item");
        VENT_PREV = new NamespacedKey(plugin, "vent_prev");
        VENT_NEXT = new NamespacedKey(plugin, "vent_next");
        VENT_EXIT = new NamespacedKey(plugin, "vent_exit");
        CAMERA_CONTROL = new NamespacedKey(plugin, "camera_control");
        CAMERA_BODY_ROOM = new NamespacedKey(plugin, "camera_body_room");
        COLOR_MARKER = new NamespacedKey(plugin, "color_marker");
        MAP_VIEW = new NamespacedKey(plugin, "map_view");
    }
}
