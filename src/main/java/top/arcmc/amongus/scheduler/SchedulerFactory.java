package top.arcmc.amongus.scheduler;

import org.bukkit.plugin.Plugin;

/**
 * 运行时自动选择 Folia / Paper 调度器。
 */
public final class SchedulerFactory {

    private SchedulerFactory() {
    }

    public static SchedulerAdapter create(Plugin plugin) {
        if (isFolia()) {
            try {
                return new FoliaScheduler(plugin);
            } catch (Throwable throwable) {
                plugin.getLogger().warning("检测到 Folia 但 FoliaScheduler 初始化失败，回退 Paper 调度器: "
                        + throwable.getMessage());
            }
        }
        return new PaperScheduler(plugin);
    }

    public static boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
