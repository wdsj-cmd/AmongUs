package top.arcmc.amongus.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.List;

/**
 * 文本工具。
 *
 * 支持 MiniMessage（&lt;red&gt;）与传统 &amp; 颜色代码。
 * 注意：MiniMessage 与 &amp; 混用时优先按 MiniMessage 解析。
 */
public final class Text {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private Text() {
    }

    public static Component parse(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        try {
            if (raw.indexOf('&') >= 0 && raw.indexOf('<') < 0) {
                return LEGACY.deserialize(raw);
            }
            return MINI.deserialize(raw);
        } catch (RuntimeException ex) {
            return Component.text(raw);
        }
    }

    public static String plain(Component component) {
        return component == null ? "" : PLAIN.serialize(component);
    }

    public static Component upright(Component component) {
        return component == null ? null : component.decoration(TextDecoration.ITALIC, false);
    }

    public static List<Component> uprightLines(List<Component> lines) {
        return lines == null ? null : lines.stream().map(Text::upright).toList();
    }

    public static String plain(String raw) {
        return plain(parse(raw));
    }
}
