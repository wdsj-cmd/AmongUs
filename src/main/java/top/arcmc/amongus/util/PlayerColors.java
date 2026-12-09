package top.arcmc.amongus.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;

/** Shared labels for the system-assigned leather hat colors. */
public final class PlayerColors {
    private PlayerColors() {}

    public static Component label(int rgb) {
        return rgb < 0 ? Component.empty() : Component.text("[" + name(rgb) + "]", TextColor.color(rgb));
    }

    public static String markup(int rgb) {
        return rgb < 0 ? "" : "<color:" + TextColor.color(rgb).asHexString() + ">[" + name(rgb) + "]</color>";
    }

    /** Minecraft has 16 dyes; nearby hat shades share the nearest dye and keep their exact name. */
    public static Material dye(int rgb) {
        return switch (rgb) {
            case 0xC51111, 0x6E1717 -> Material.RED_DYE;
            case 0x132ED1 -> Material.BLUE_DYE;
            case 0x117F2D -> Material.GREEN_DYE;
            case 0xED54BA, 0xEDB8B8, 0xEC7578 -> Material.PINK_DYE;
            case 0xEF7D0D -> Material.ORANGE_DYE;
            case 0xF5F557, 0xF5F5A0 -> Material.YELLOW_DYE;
            case 0x3F474E -> Material.BLACK_DYE;
            case 0xD6E0F0 -> Material.WHITE_DYE;
            case 0x6B2FBB -> Material.PURPLE_DYE;
            case 0x71491E, 0x9F7B5E -> Material.BROWN_DYE;
            case 0x38FEDC -> Material.CYAN_DYE;
            case 0x50EF39 -> Material.LIME_DYE;
            case 0xB8B8B8 -> Material.LIGHT_GRAY_DYE;
            default -> Material.GRAY_DYE;
        };
    }

    public static String name(int rgb) {
        return switch (rgb) {
            case 0xC51111 -> "红色";
            case 0x132ED1 -> "蓝色";
            case 0x117F2D -> "绿色";
            case 0xED54BA -> "粉色";
            case 0xEF7D0D -> "橙色";
            case 0xF5F557 -> "黄色";
            case 0x3F474E -> "黑色";
            case 0xD6E0F0 -> "白色";
            case 0x6B2FBB -> "紫色";
            case 0x71491E -> "棕色";
            case 0x38FEDC -> "青色";
            case 0x50EF39 -> "黄绿色";
            case 0x6E1717 -> "栗色";
            case 0xEDB8B8 -> "浅粉色";
            case 0xB8B8B8 -> "浅灰色";
            case 0x9F7B5E -> "棕褐色";
            case 0xEC7578 -> "珊瑚色";
            case 0xF5F5A0 -> "淡黄色";
            case 0x8A8A8A -> "灰色";
            case 0x5E5E5E -> "深灰色";
            default -> "#%06X".formatted(rgb & 0xFFFFFF);
        };
    }
}
