package top.arcmc.amongus.storage;

import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 房主偏好内存缓存。
 *
 * - 进服时（AsyncPlayerPreLoginEvent 异步线程）预加载；
 * - 游戏逻辑只读缓存；
 * - 修改后先写缓存，再由全局定时器合并写库。
 */
public final class PreferenceCache {

    private final JavaPlugin plugin;
    private final SettingsRepository repository;
    private final PluginConfig config;

    private final Map<UUID, RoomSettings> cache = new ConcurrentHashMap<>();
    private final Map<UUID, CompletableFuture<RoomSettings>> loads = new HashMap<>();
    private final Map<UUID, PendingMutation> dirty = new HashMap<>();
    private TaskHandle flushTask;
    private boolean closed;

    private static final class PendingMutation {
        private final RoomSettings settings;
        private CompletableFuture<Void> inFlight;
        private boolean loggedFailure;

        private PendingMutation(RoomSettings settings) {
            this.settings = settings;
        }
    }

    public PreferenceCache(JavaPlugin plugin, SettingsRepository repository,
                           PluginConfig config, SchedulerAdapter scheduler) {
        this.plugin = plugin;
        this.repository = repository;
        this.config = config;
        this.flushTask = scheduler.runGlobalTimer(this::flushDirty, 20L, 20L);
    }

    public RoomSettings defaults() {
        return config.defaultRoomSettings();
    }

    public RoomSettings getOrDefault(UUID playerId) {
        if (playerId == null) {
            return defaults();
        }
        RoomSettings settings = cache.get(playerId);
        if (settings != null) {
            return settings;
        }
        preloadAsync(playerId, null);
        return defaults();
    }

    public RoomSettings getIfPresent(UUID playerId) {
        return playerId == null ? null : cache.get(playerId);
    }

    /**
     * 异步线程阻塞预加载（只应在 AsyncPlayerPreLoginEvent 中使用）。
     */
    public void preloadBlocking(UUID playerId) {
        if (playerId == null || cache.containsKey(playerId)) {
            return;
        }
        try {
            load(playerId).get(3, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (Exception exception) {
            plugin.getLogger().fine("预加载偏好失败: " + playerId + " / " + exception.getMessage());
        }
    }

    public void preloadAsync(UUID playerId, Consumer<RoomSettings> callback) {
        if (playerId == null) {
            if (callback != null) {
                callback.accept(defaults());
            }
            return;
        }
        load(playerId).whenComplete((loaded, error) -> {
            if (error != null) {
                plugin.getLogger().fine("读取偏好失败: " + playerId + " / " + error.getMessage());
            }
            if (callback != null) {
                callback.accept(loaded == null ? cache.getOrDefault(playerId, defaults()) : loaded);
            }
        });
    }

    private synchronized CompletableFuture<RoomSettings> load(UUID playerId) {
        RoomSettings cached = cache.get(playerId);
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }
        if (closed || dirty.containsKey(playerId)) {
            return CompletableFuture.completedFuture(defaults());
        }
        CompletableFuture<RoomSettings> pending = loads.get(playerId);
        if (pending != null) {
            return pending;
        }
        CompletableFuture<RoomSettings> result = new CompletableFuture<>();
        loads.put(playerId, result);
        repository.load(playerId).whenComplete((loaded, error) -> completeLoad(playerId, result, loaded, error));
        return result;
    }

    private void completeLoad(UUID playerId, CompletableFuture<RoomSettings> result,
                              RoomSettings loaded, Throwable error) {
        RoomSettings value = loaded == null ? defaults() : loaded;
        synchronized (this) {
            if (!loads.remove(playerId, result)) {
                value = cache.getOrDefault(playerId, defaults());
                error = null;
            } else if (error == null) {
                cache.put(playerId, value);
            }
        }
        if (error == null) {
            result.complete(value);
        } else {
            result.completeExceptionally(error);
        }
    }

    public synchronized void set(UUID playerId, RoomSettings settings) {
        if (closed || playerId == null || settings == null) {
            return;
        }
        loads.remove(playerId);
        cache.put(playerId, settings);
        dirty.put(playerId, new PendingMutation(settings));
    }

    public synchronized void delete(UUID playerId) {
        if (closed || playerId == null) {
            return;
        }
        loads.remove(playerId);
        cache.remove(playerId);
        dirty.put(playerId, new PendingMutation(null));
        flush(playerId);
    }

    public synchronized void flush(UUID playerId) {
        PendingMutation mutation = dirty.get(playerId);
        if (closed || mutation == null || mutation.inFlight != null) {
            return;
        }
        mutation.inFlight = write(playerId, mutation);
        mutation.inFlight.whenComplete((ignored, error) -> completeWrite(playerId, mutation, error));
    }

    private CompletableFuture<Void> write(UUID playerId, PendingMutation mutation) {
        return mutation.settings == null ? repository.delete(playerId) : repository.save(playerId, mutation.settings);
    }

    private synchronized void completeWrite(UUID playerId, PendingMutation mutation, Throwable error) {
        if (dirty.get(playerId) != mutation) {
            return;
        }
        if (error == null) {
            dirty.remove(playerId);
        } else {
            mutation.inFlight = null;
            if (!mutation.loggedFailure) {
                mutation.loggedFailure = true;
                String action = mutation.settings == null ? "删除偏好失败" : "保存偏好失败";
                plugin.getLogger().warning(action + "，稍后重试: " + playerId + " / " + error.getMessage());
            }
        }
    }

    /**
     * 全局定时器每 20 tick 调用一次，合并写库。
     */
    public synchronized void flushDirty() {
        for (UUID playerId : new ArrayList<>(dirty.keySet())) {
            flush(playerId);
        }
    }

    public void close() {
        Map<UUID, PendingMutation> pending;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            flushTask.cancel();
            pending = new HashMap<>(dirty);
            dirty.clear();
            loads.clear();
            cache.clear();
        }
        List<CompletableFuture<Void>> writes = new ArrayList<>(pending.size());
        for (var entry : pending.entrySet()) {
            UUID playerId = entry.getKey();
            PendingMutation mutation = entry.getValue();
            CompletableFuture<Void> written = mutation.inFlight == null
                    ? write(playerId, mutation)
                    : mutation.inFlight.exceptionallyCompose(error -> write(playerId, mutation));
            writes.add(written.exceptionally(error -> {
                plugin.getLogger().warning("关闭时写入偏好失败: " + playerId + " / " + error.getMessage());
                return null;
            }));
        }
        try {
            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).get(3, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (Exception exception) {
            plugin.getLogger().warning("关闭时偏好写入尚未完成: " + exception.getMessage());
        }
    }
}
