package top.arcmc.amongus.hook;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.Plugin;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.scheduler.SchedulerAdapter;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * TrChat 联动（全部反射，避免 TabooLib 运行时类加载问题）。
 *
 * 安全边界：
 * - 死者消息在 AsyncChatEvent LOWEST 被取消并由本插件投递，不进入 TrChat；
 * - 活人消息走 TrChat 频道，但 TrChatReceiveEvent 逐收件人过滤；
 * - TrChatSendEvent/TrChatPrivateEvent 做频道/私聊兜底；
 * - 频道权限与成员只是 UX，不是安全边界。
 */
public final class TrChatHook extends PlainChatService {

    private final Map<UUID, Map<String, PermissionAttachment>> attachments = new ConcurrentHashMap<>();
    private final List<Listener> listeners = new ArrayList<>();

    private volatile boolean available;
    private Plugin trchatPlugin;
    private ClassLoader loader;

    private Object channelCompanion;
    private Object chatSessionCompanion;
    private Object settingsInstance;
    private Object chatListener;
    private Object trchatBukkit;
    private Method joinMethod;
    private Method getChannelsMethod;
    private Method channelGetListenersMethod;
    private Method channelGetSettings;
    private Method channelIsPrivate;
    private Method channelUsesProxy;
    private Method getSessionMethod;
    private Method sessionGetChannelMethod;
    private Method getDefaultChannelMethod;
    private Method isPaperEnvironment;
    private Method isDisabledWorld;

    private Class<?> sendEventClass;
    private Class<?> receiveEventClass;
    private Class<?> privateEventClass;
    private Method sendGetPlayer;
    private Method sendGetChannel;
    private Method receiveGetReceiver;
    private Method receiveGetSender;
    private Method privateGetSender;
    private Method privateGetReceiver;
    private Method channelGetId;

    public TrChatHook(Amongus plugin, PluginConfig config, Messages messages,
                      GameManager games, SchedulerAdapter scheduler) {
        super(plugin, config, messages, games, scheduler);
    }

    @Override
    public String mode() {
        return paperListenerReady() && channelsReady() ? "TRCHAT" : "PLAIN";
    }

    private boolean isAvailable() {
        return available && trchatPlugin.isEnabled();
    }

    @Override
    public void enable() {
        trchatPlugin = Bukkit.getPluginManager().getPlugin("TrChat");
        if (trchatPlugin == null || !trchatPlugin.isEnabled()) {
            plugin.getLogger().info("TrChat 不存在或未启用，聊天降级为 PLAIN。");
            return;
        }
        loader = trchatPlugin.getClass().getClassLoader();
        try {
            loadReflection();
            createChannels();
            registerEvents();
            available = true;
            boolean ready = channelsReady();
            plugin.getLogger().info("TrChat 联动已启用 | 对局频道=" + config.gameChannel()
                    + " | 死者频道=" + config.deadChannel()
                    + " | channelsReady=" + ready);
            if (!ready) {
                plugin.getLogger().warning("TrChat 对局频道未就绪，使用 PLAIN 投递。");
            }
        } catch (Throwable throwable) {
            available = false;
            unregisterEvents();
            plugin.getLogger().warning("TrChat 接口不兼容，聊天降级为 PLAIN: " + throwable);
        }
    }

    private void loadReflection() throws Exception {
        Class<?> channelClass = Class.forName("me.arasple.mc.trchat.module.display.channel.Channel", true, loader);
        Class<?> chatSessionClass = Class.forName("me.arasple.mc.trchat.module.display.ChatSession", true, loader);
        Class<?> settingsClass = Class.forName("me.arasple.mc.trchat.module.conf.file.Settings", true, loader);
        Class<?> listenerClass = Class.forName("me.arasple.mc.trchat.module.internal.listener.ListenerChat", true, loader);
        Class<?> bukkitClass = Class.forName("me.arasple.mc.trchat.module.internal.TrChatBukkit", true, loader);

        channelCompanion = channelClass.getField("Companion").get(null);
        chatSessionCompanion = chatSessionClass.getField("Companion").get(null);
        settingsInstance = settingsClass.getField("INSTANCE").get(null);
        chatListener = listenerClass.getField("INSTANCE").get(null);
        trchatBukkit = bukkitClass.getField("INSTANCE").get(null);

        joinMethod = channelCompanion.getClass().getMethod("join", Player.class, String.class, boolean.class);
        getChannelsMethod = channelCompanion.getClass().getMethod("getChannels");
        channelGetListenersMethod = channelClass.getMethod("getListeners");
        channelGetSettings = channelClass.getMethod("getSettings");
        channelIsPrivate = channelGetSettings.getReturnType().getMethod("isPrivate");
        channelUsesProxy = channelGetSettings.getReturnType().getMethod("getProxy");
        getSessionMethod = chatSessionCompanion.getClass().getMethod("getSession", Player.class);
        sessionGetChannelMethod = chatSessionClass.getMethod("getChannel");
        getDefaultChannelMethod = settingsClass.getMethod("getDefaultChannel");
        isPaperEnvironment = bukkitClass.getMethod("isPaperEnv");
        isDisabledWorld = listenerClass.getDeclaredMethod("isDisabledWorld", Player.class);
        isDisabledWorld.setAccessible(true);

        sendEventClass = Class.forName("me.arasple.mc.trchat.api.event.TrChatSendEvent", true, loader);
        receiveEventClass = Class.forName("me.arasple.mc.trchat.api.event.TrChatReceiveEvent", true, loader);
        privateEventClass = Class.forName("me.arasple.mc.trchat.api.event.TrChatPrivateEvent", true, loader);
        sendGetPlayer = sendEventClass.getMethod("getPlayer");
        sendGetChannel = sendEventClass.getMethod("getChannel");
        receiveGetReceiver = receiveEventClass.getMethod("getReceiver");
        receiveGetSender = receiveEventClass.getMethod("getSender");
        privateGetSender = privateEventClass.getMethod("getSender");
        privateGetReceiver = privateEventClass.getMethod("getReceiver");
        channelGetId = channelClass.getMethod("getId");
    }

    private void registerEvents() {
        registerEvent(sendEventClass, this::handleSend);
        registerEvent(receiveEventClass, this::handleReceive);
        registerEvent(privateEventClass, this::handlePrivate);
    }

    private void registerEvent(Class<?> eventClass, Consumer<Event> handler) {
        if (!Cancellable.class.isAssignableFrom(eventClass)) {
            throw new IllegalArgumentException(eventClass.getName() + " is not cancellable");
        }
        Listener listener = new Listener() {};
        listeners.add(listener);
        plugin.getServer().getPluginManager().registerEvent(eventClass.asSubclass(Event.class),
                listener, EventPriority.HIGHEST, (ignored, event) -> {
                    // TabooLib 的多个代理事件共用 HandlerList。
                    if (eventClass.isInstance(event)) {
                        handler.accept(event);
                    }
                }, plugin, false);
    }

    private void unregisterEvents() {
        for (Listener listener : listeners) {
            HandlerList.unregisterAll(listener);
        }
        listeners.clear();
    }

    private boolean paperListenerReady() {
        if (!isAvailable()) {
            return false;
        }
        try {
            if (!Boolean.TRUE.equals(isPaperEnvironment.invoke(trchatBukkit))) {
                return false;
            }
            for (var listener : AsyncChatEvent.getHandlerList().getRegisteredListeners()) {
                if (listener.getPlugin() == trchatPlugin) {
                    return true;
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return false;
    }

    private boolean channelsReady() {
        return !config.gameChannel().equalsIgnoreCase(config.deadChannel())
                && isLocalPublicChannel(findChannel(config.gameChannel()))
                && isLocalPublicChannel(findChannel(config.deadChannel()));
    }

    private boolean isLocalPublicChannel(Object channel) {
        if (channel == null) {
            return false;
        }
        try {
            Object settings = channelGetSettings.invoke(channel);
            return Boolean.FALSE.equals(channelUsesProxy.invoke(settings))
                    && Boolean.FALSE.equals(channelIsPrivate.invoke(settings));
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private void createChannels() {
        File directory = new File(trchatPlugin.getDataFolder(), "channels");
        if (!directory.exists() && !directory.mkdirs()) {
            plugin.getLogger().warning("无法创建 TrChat channels 目录。");
            return;
        }
        writeChannel(new File(directory, safeFileName(config.gameChannel()) + ".yml"),
                channelYaml(config.gamePermission(), "&8[&b对局&8] ", "&f%player_name%", "f"));
        writeChannel(new File(directory, safeFileName(config.deadChannel()) + ".yml"),
                channelYaml(config.deadPermission(), "&8[&7死者&8] ", "&7%player_name%", "7"));

        if (!reloadChannelsReflectively()) {
            plugin.getLogger().warning("无法自动重载 TrChat 频道，请重启服务器或手动执行 /trchat reload。");
        }
    }

    /**
     * 通过 TabooLib 的 console() 适配器直接调用 ChannelManager.loadChannels。
     *
     * 不使用 Bukkit.dispatchCommand：Folia 的 onEnable 线程不是主线程，会抛
     * "Dispatching command async"。
     */
    private boolean reloadChannelsReflectively() {
        try {
            Class<?> adapter = Class.forName(
                    "me.arasple.mc.trchat.taboolib.common.platform.function.AdapterKt", true, loader);
            Object console = adapter.getMethod("console").invoke(null);

            Class<?> trChatClass = Class.forName("me.arasple.mc.trchat.TrChat", true, loader);
            Object trChat = trChatClass.getField("INSTANCE").get(null);
            Object api = trChatClass.getMethod("api").invoke(trChat);
            Class<?> apiClass = Class.forName("me.arasple.mc.trchat.api.TrChatAPI", true, loader);
            Object channelManager = apiClass.getMethod("getChannelManager").invoke(api);
            if (channelManager == null) {
                return false;
            }
            Method load = null;
            for (Method method : channelManager.getClass().getMethods()) {
                if (method.getName().equals("loadChannels") && method.getParameterCount() == 1) {
                    load = method;
                    break;
                }
            }
            if (load == null) {
                return false;
            }
            load.invoke(channelManager, console);
            plugin.getLogger().info("已通过 TrChat API 重载频道。");
            return true;
        } catch (Throwable throwable) {
            plugin.getLogger().warning("反射重载 TrChat 频道失败: " + throwable);
            return false;
        }
    }

    private void writeChannel(File file, String content) {
        if (file.exists()) {
            return;
        }
        try {
            Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
            plugin.getLogger().info("已创建 TrChat 频道配置: " + file.getName());
        } catch (Exception exception) {
            plugin.getLogger().warning("无法写入 TrChat 频道配置 " + file.getName() + ": " + exception.getMessage());
        }
    }

    private static String safeFileName(String id) {
        return id.replaceAll("[^A-Za-z0-9_\\-]", "_");
    }

    private static String channelYaml(String permission, String prefix, String player, String color) {
        return """
                # Generated by AmongUs. Do not add this channel to misidechat's trchat.channels.
                Options:
                  Target: ALL
                  Always-Listen: true
                  Join-Permission: '%s'
                  Listen-Permission: '%s'
                  Proxy: false

                Formats:
                  - condition: ~
                    priority: 100
                    prefix:
                      part-before-player:
                        text: '%s'
                      player:
                        text: '%s'
                      part-before-msg:
                        text: '&8: '
                    msg:
                      default-color: '%s'
                """.formatted(permission, permission, prefix, player, color);
    }

    @Override
    public boolean onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room == null) {
            return false;
        }
        PlayerGameState state = room.participant(player.getUniqueId());
        if (state == null) {
            return false;
        }
        if (state.isDead()) {
            return super.onChat(event);
        }
        if (config.aliveOnlyInMeeting() && room.state() != GameState.MEETING) {
            event.setCancelled(true);
            player.sendActionBar(messages.chat("chat.alive-meeting-only"));
            return true;
        }
        if (!canUseTrChat(player)) {
            return super.onChat(event);
        }
        // TrChat 独立投递。若联动在处理过程中失效，禁止原版聊天再广播。
        event.viewers().clear();
        return false;
    }

    private boolean canUseTrChat(Player player) {
        if (!paperListenerReady() || !channelsReady()) {
            return false;
        }
        Object gameChannel = findChannel(config.gameChannel());
        try {
            return gameChannel != null
                    && Boolean.FALSE.equals(isDisabledWorld.invoke(chatListener, player))
                    && sessionChannel(player) == gameChannel;
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    @Override
    protected boolean supportsDeadPrivate() {
        return paperListenerReady() && channelsReady();
    }

    private void handleSend(Event event) {
        try {
            Player player = (Player) sendGetPlayer.invoke(event);
            if (player == null) {
                return;
            }
            GameRoom room = games.gameOf(player.getUniqueId());
            if (room == null) {
                return;
            }
            PlayerGameState state = room.participant(player.getUniqueId());
            if (state == null) {
                return;
            }
            Object channel = sendGetChannel.invoke(event);
            String id = channel == null ? null : (String) channelGetId.invoke(channel);
            String expected = state.isDead() ? config.deadChannel() : config.gameChannel();
            if (id == null || !id.equalsIgnoreCase(expected) || !isLocalPublicChannel(channel)) {
                cancel(event);
                player.sendMessage(messages.chat(state.isDead()
                        ? "chat.dead-channel-only" : "chat.game-channel-only"));
            } else if (!state.isDead() && config.aliveOnlyInMeeting() && room.state() != GameState.MEETING) {
                cancel(event);
                player.sendActionBar(messages.chat("chat.alive-meeting-only"));
            }
        } catch (ReflectiveOperationException ignored) {
            cancel(event);
        }
    }

    private void handleReceive(Event event) {
        try {
            CommandSender receiver = (CommandSender) receiveGetReceiver.invoke(event);
            if (!(receiver instanceof Player target)) {
                return;
            }
            UUID senderId = (UUID) receiveGetSender.invoke(event);
            if (senderId == null) {
                return;
            }
            GameRoom room = games.gameOf(senderId);
            if (room == null) {
                return;
            }
            PlayerGameState senderState = room.participant(senderId);
            if (senderState == null) {
                return;
            }
            PlayerGameState targetState = room.participant(target.getUniqueId());

            if (senderState.isDead()) {
                if (targetState == null || !targetState.isDead()) {
                    cancel(event);
                }
                return;
            }
            if (!canReceiveAliveChat(room, target.getUniqueId(), config.aliveScopeOnly())) {
                cancel(event);
            }
        } catch (ReflectiveOperationException ignored) {
            cancel(event);
        }
    }

    private void handlePrivate(Event event) {
        try {
            Player sender = (Player) privateGetSender.invoke(event);
            if (sender == null) {
                return;
            }
            GameRoom room = games.gameOf(sender.getUniqueId());
            if (room == null) {
                return;
            }
            PlayerGameState senderState = room.participant(sender.getUniqueId());
            if (senderState == null) {
                return;
            }
            String receiverName = (String) privateGetReceiver.invoke(event);
            Player target = Bukkit.getPlayerExact(receiverName);
            GameRoom targetRoom = target == null ? null : games.gameOf(target.getUniqueId());
            PlayerGameState targetState = targetRoom == room && target != null
                    ? room.participant(target.getUniqueId()) : null;

            if (senderState.isDead()) {
                boolean allowed = config.allowDeadToDeadPrivate()
                        && targetState != null && targetState.isDead();
                if (!allowed) {
                    cancel(event);
                    sender.sendMessage(messages.chat("chat.dead-private-blocked"));
                }
                return;
            }
            boolean allowed = target == null ? !config.aliveScopeOnly()
                    : canReceiveAliveChat(room, target.getUniqueId(), config.aliveScopeOnly());
            if (!allowed) {
                cancel(event);
                sender.sendMessage(messages.chat("chat.private-blocked"));
            }
        } catch (ReflectiveOperationException ignored) {
            cancel(event);
        }
    }

    private static void cancel(Event event) {
        if (event instanceof Cancellable cancellable) {
            cancellable.setCancelled(true);
        }
    }

    @Override
    public void onGameStart(GameRoom room) {
        if (!available) {
            return;
        }
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player == null) {
                continue;
            }
            String original = sessionChannelId(player);
            if (original == null || isOurChannel(original)) {
                original = defaultChannelId();
            }
            state.setOriginalChannel(original);
            grantAndJoin(player, config.gamePermission(), config.gameChannel());
        }
    }

    @Override
    public void onPlayerDeath(PlayerGameState state) {
        if (!available) {
            return;
        }
        Player player = state.player();
        if (player != null) {
            grantAndJoin(player, config.deadPermission(), config.deadChannel());
        }
    }

    @Override
    public void onGameEnd(GameRoom room) {
        if (!available) {
            return;
        }
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player != null) {
                restore(player, state.originalChannel());
            }
        }
    }

    @Override
    public void onPlayerQuit(Player player) {
        if (!available) {
            return;
        }
        cleanup(player);
    }

    @Override
    public void onPlayerJoin(Player player) {
        if (!available) {
            return;
        }
        // 旧 Player 对象的 PermissionAttachment 已随断线失效，先清掉缓存，
        // 否则重连时 grantAndJoin 会误以为权限还在而跳过授予。
        attachments.remove(player.getUniqueId());
        GameRoom room = games.gameOf(player.getUniqueId());
        if (room != null) {
            PlayerGameState state = room.participant(player.getUniqueId());
            if (state != null) {
                onPlayerReconnect(player, room, state);
                return;
            }
        }
        resetStaleChannel(player);
    }

    @Override
    public void onPlayerReconnect(Player player, GameRoom room, PlayerGameState state) {
        if (!available) {
            return;
        }
        if (state.isDead()) {
            grantAndJoin(player, config.deadPermission(), config.deadChannel());
        } else {
            grantAndJoin(player, config.gamePermission(), config.gameChannel());
        }
    }

    private void resetStaleChannel(Player player) {
        String stored = sessionChannelId(player);
        if (stored == null || !isOurChannel(stored)) {
            return;
        }
        plugin.getLogger().info("重置残留频道: " + player.getName() + " (" + stored + ")");
        removeAttachments(player);
        removeOurListeners(player.getName());
        joinDefaultOr(player, defaultChannelId());
    }

    private void grantAndJoin(Player player, String permission, String channelId) {
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline() || !isAvailable()) {
                return;
            }
            if (channelId.equalsIgnoreCase(config.deadChannel())) {
                // TrChat 的提及通知使用频道的监听者名单，而非消息被过滤后的收件人。
                removeName(config.gameChannel(), player.getName());
                removeAttachment(player, config.gamePermission());
            }
            if (!paperListenerReady() || !channelsReady()) {
                return;
            }
            Map<String, PermissionAttachment> map = attachments.computeIfAbsent(
                    player.getUniqueId(), ignored -> new ConcurrentHashMap<>());
            if (!map.containsKey(permission)) {
                PermissionAttachment attachment = player.addAttachment(plugin, permission, true);
                if (attachment != null) {
                    map.put(permission, attachment);
                    player.recalculatePermissions();
                }
            }
            if (!joinChannel(player, channelId)) {
                plugin.getLogger().warning("[Chat] 加入 TrChat 频道失败 player="
                        + player.getName() + " channel=" + channelId
                        + " att=" + hasAttachment(player, permission));
            }
        });
    }

    private void cleanup(Player player) {
        scheduler.runAtEntity(player, () -> {
            removeAttachments(player);
            removeOurListeners(player.getName());
            joinDefaultOr(player, defaultChannelId());
        });
    }

    private void restore(Player player, String originalChannel) {
        scheduler.runAtEntity(player, () -> {
            removeAttachments(player);
            removeOurListeners(player.getName());
            joinDefaultOr(player, originalChannel);
        });
    }

    private void removeAttachments(Player player) {
        Map<String, PermissionAttachment> map = attachments.remove(player.getUniqueId());
        if (map == null) {
            return;
        }
        for (PermissionAttachment attachment : map.values()) {
            try {
                player.removeAttachment(attachment);
            } catch (RuntimeException ignored) {
            }
        }
        player.recalculatePermissions();
    }

    private void removeAttachment(Player player, String permission) {
        Map<String, PermissionAttachment> map = attachments.get(player.getUniqueId());
        PermissionAttachment attachment = map == null ? null : map.remove(permission);
        if (attachment != null) {
            player.removeAttachment(attachment);
            player.recalculatePermissions();
        }
    }

    private void removeOurListeners(String playerName) {
        removeName(config.gameChannel(), playerName);
        removeName(config.deadChannel(), playerName);
    }

    private void removeName(String channelId, String playerName) {
        try {
            Object channel = findChannel(channelId);
            if (channel == null) {
                return;
            }
            Object listeners = channelGetListenersMethod.invoke(channel);
            if (listeners instanceof Set<?> set) {
                set.remove(playerName);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean joinChannel(Player player, String channelId) {
        if (channelId == null || channelId.isBlank()) {
            return false;
        }
        try {
            if (findChannel(channelId) == null) {
                return false;
            }
            Object result = joinMethod.invoke(channelCompanion, player, channelId, false);
            return Boolean.TRUE.equals(result);
        } catch (Throwable throwable) {
            plugin.getLogger().fine("加入 TrChat 频道失败: " + channelId + " / " + throwable.getMessage());
            return false;
        }
    }

    private void joinDefaultOr(Player player, String channelId) {
        String target = channelId;
        if (target == null || target.isBlank() || isOurChannel(target)) {
            target = defaultChannelId();
        }
        if (!joinChannel(player, target)) {
            String fallback = defaultChannelId();
            if (fallback != null && !fallback.equalsIgnoreCase(target)) {
                joinChannel(player, fallback);
            }
        }
    }

    private Object sessionChannel(Player player) throws ReflectiveOperationException {
        Object session = getSessionMethod.invoke(chatSessionCompanion, player);
        return session == null ? null : sessionGetChannelMethod.invoke(session);
    }

    private String sessionChannelId(Player player) {
        try {
            Object channel = sessionChannel(player);
            return channel == null ? null : (String) channelGetId.invoke(channel);
        } catch (Throwable throwable) {
            return null;
        }
    }

    private String defaultChannelId() {
        try {
            return (String) getDefaultChannelMethod.invoke(settingsInstance);
        } catch (Throwable throwable) {
            return "Normal";
        }
    }

    private boolean isOurChannel(String id) {
        return id != null && (id.equalsIgnoreCase(config.gameChannel())
                || id.equalsIgnoreCase(config.deadChannel()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> channels() throws Exception {
        return (Map<String, Object>) getChannelsMethod.invoke(channelCompanion);
    }

    private Object findChannel(String id) {
        if (id == null) {
            return null;
        }
        try {
            Map<String, Object> map = channels();
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(id)) {
                    return entry.getValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public String debugInfo(Player player) {
        String base = super.debugInfo(player);
        String session = sessionChannelId(player);
        return base
                + " session=" + session
                + " channelsReady=" + channelsReady()
                + " gameAtt=" + hasAttachment(player, config.gamePermission())
                + " deadAtt=" + hasAttachment(player, config.deadPermission());
    }

    @Override
    public boolean debugTryJoin(Player player, String channel) {
        return joinChannel(player, channel);
    }

    private boolean hasAttachment(Player player, String permission) {
        Map<String, PermissionAttachment> map = attachments.get(player.getUniqueId());
        return map != null && map.containsKey(permission);
    }

    @Override
    public void disable() {
        if (!available) {
            return;
        }
        unregisterEvents();
        for (Player player : Bukkit.getOnlinePlayers()) {
            removeAttachments(player);
            removeOurListeners(player.getName());
            String channel = sessionChannelId(player);
            if (isOurChannel(channel)) {
                joinDefaultOr(player, defaultChannelId());
            }
        }
        attachments.clear();
        available = false;
    }
}
