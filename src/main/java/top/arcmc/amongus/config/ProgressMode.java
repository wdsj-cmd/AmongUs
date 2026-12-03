package top.arcmc.amongus.config;

import java.util.Locale;

/**
 * 任务进度条更新模式。
 */
public enum ProgressMode {
    ALWAYS,
    MEETING,
    NEVER;

    public static ProgressMode parse(String raw, ProgressMode fallback) {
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
