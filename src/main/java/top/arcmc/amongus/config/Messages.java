package top.arcmc.amongus.config;

import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * MiniMessage 文本读取。
 *
 * chat(...) 会自动加 prefix；component(...)/list(...) 不加。
 * 占位符格式：{name}。
 */
public final class Messages {

    private final JavaPlugin plugin;
    private FileConfiguration config;
    private String prefix;

    public Messages(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        this.config = plugin.getConfig();
        this.prefix = config.getString("prefix", "<dark_gray>[<red>AU<dark_gray>] <gray>");
    }

    public Component chat(String key, Object... placeholders) {
        return Text.parse(prefix + apply(raw(key), placeholders));
    }

    public Component component(String key, Object... placeholders) {
        return Text.parse(apply(raw(key), placeholders));
    }

    public String text(String key, Object... placeholders) {
        return apply(raw(key), placeholders);
    }

    public List<Component> list(String key, Object... placeholders) {
        List<String> lines = config.getStringList("messages." + key);
        List<Component> result = new ArrayList<>(lines.size());
        for (String line : lines) {
            result.add(Text.parse(apply(line, placeholders)));
        }
        return result;
    }

    public String raw(String key) {
        String value = config.getString("messages." + key);
        if (value == null) {
            return "<red>Missing message: " + key;
        }
        return value;
    }

    private static String apply(String text, Object... placeholders) {
        if (text == null || placeholders == null || placeholders.length < 2) {
            return text == null ? "" : text;
        }
        String result = text;
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            if (placeholders[i] == null) {
                continue;
            }
            result = result.replace("{" + placeholders[i] + "}", String.valueOf(placeholders[i + 1]));
        }
        return result;
    }
}
