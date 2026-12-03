package top.arcmc.amongus.task;

import java.util.Locale;

/**
 * 任务类别。长任务两步仍只算 1 个任务。
 */
public enum TaskCategory {
    COMMON,
    SHORT,
    LONG;

    public static TaskCategory parse(String raw, TaskCategory fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
