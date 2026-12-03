package top.arcmc.amongus;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.command.AmongusCommand;
import top.arcmc.amongus.command.DebugCommand;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.FreezeController;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.PlayerStateResetter;
import top.arcmc.amongus.hook.ChatService;
import top.arcmc.amongus.hook.PlainChatService;
import top.arcmc.amongus.hook.TrChatHook;
import top.arcmc.amongus.gui.GuiListener;
import top.arcmc.amongus.gui.MainMenuGui;
import top.arcmc.amongus.gui.RoleSettingsGui;
import top.arcmc.amongus.gui.SettingsGui;
import top.arcmc.amongus.listener.ChatCommandGuard;
import top.arcmc.amongus.listener.ChatListener;
import top.arcmc.amongus.listener.FreezeListener;
import top.arcmc.amongus.listener.GameInteractListener;
import top.arcmc.amongus.listener.MatchCommandGuard;
import top.arcmc.amongus.listener.PlayerConnectionListener;
import top.arcmc.amongus.listener.ProtectionListener;
import top.arcmc.amongus.map.MapConfigLoader;
import top.arcmc.amongus.packet.AmongusPacketListener;
import top.arcmc.amongus.packet.CorpseManager;
import top.arcmc.amongus.packet.EntityRangeGuard;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.packet.RoomLabels;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.RoleRegistry;
import top.arcmc.amongus.task.TaskClickRegistry;
import top.arcmc.amongus.task.TaskRegistry;
import top.arcmc.amongus.task.impl.AsteroidTask;
import top.arcmc.amongus.task.impl.CourseTask;
import top.arcmc.amongus.task.impl.HeadingTask;
import top.arcmc.amongus.task.impl.RefuelTask;
import top.arcmc.amongus.task.impl.VentCleaningTask;
import top.arcmc.amongus.task.impl.WasteTask;
import top.arcmc.amongus.task.impl.DataTransferTask;
import top.arcmc.amongus.task.impl.DivertPowerTask;
import top.arcmc.amongus.task.impl.ManifoldTask;
import top.arcmc.amongus.task.impl.PasswordTask;
import top.arcmc.amongus.task.impl.SampleTask;
import top.arcmc.amongus.task.impl.ScanTask;
import top.arcmc.amongus.task.impl.SequenceTask;
import top.arcmc.amongus.task.impl.ShieldsTask;
import top.arcmc.amongus.task.impl.SwipeTask;
import top.arcmc.amongus.task.impl.WiresTask;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.SchedulerFactory;
import top.arcmc.amongus.storage.Database;
import top.arcmc.amongus.storage.MatchRepository;
import top.arcmc.amongus.storage.PreferenceCache;
import top.arcmc.amongus.storage.SettingsRepository;
import top.arcmc.amongus.util.Keys;

/**
 * Among Us 插件入口。
 *
 * 阶段 1：骨架、调度器、配置/地图、选图菜单、排队/房主/地图锁、debug 基础。
 */
public final class Amongus extends JavaPlugin {

    private PluginConfig pluginConfig;
    private Messages messages;
    private SchedulerAdapter scheduler;
    private top.arcmc.amongus.game.NametagHider nametagHider;
    private MapConfigLoader mapConfigLoader;
    private GameManager gameManager;
    private MainMenuGui mainMenu;
    private Database database;
    private MatchRepository matchRepository;
    private PlayerStateResetter playerStateResetter;
    private PreferenceCache preferences;
    private RoleRegistry roleRegistry;
    private FreezeController freezeController;
    private SettingsGui settingsGui;
    private RoleSettingsGui roleSettingsGui;
    private VirtualEntityManager virtualEntities;
    private RoomLabels roomLabels;
    private CorpseManager corpses;
    private PlayerVisibility visibility;
    private TaskRegistry taskRegistry;
    private TaskClickRegistry taskClickRegistry;
    private top.arcmc.amongus.vent.VentClickRegistry ventClickRegistry;
    private ChatService chatService;
    private PacketListenerCommon packetListenerRegistration;
    private PacketListenerCommon nametagListenerRegistration;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Keys.init(this);

        pluginConfig = new PluginConfig(this);
        messages = new Messages(this);
        scheduler = SchedulerFactory.create(this);
        nametagHider = new top.arcmc.amongus.game.NametagHider(scheduler);
        mapConfigLoader = new MapConfigLoader(this);
        database = switch (pluginConfig.databaseType().trim().toLowerCase(java.util.Locale.ROOT)) {
            case "sqlite" -> new Database(this, pluginConfig.databaseFile());
            case "mysql" -> new Database(this, pluginConfig.mysqlSettings());
            default -> throw new IllegalArgumentException("database.type 必须是 sqlite 或 mysql");
        };
        matchRepository = new MatchRepository(database, getLogger());
        // 待恢复的快照及其记录由仓库保留，清理已完成的历史对局。
        matchRepository.purgeOlderThan(pluginConfig.matchRecordRetentionDays());
        scheduler.runGlobalTimer(() -> matchRepository.purgeOlderThan(
                pluginConfig.matchRecordRetentionDays()), 20L * 60L * 60L * 6L, 20L * 60L * 60L * 6L);
        SettingsRepository settingsRepository = new SettingsRepository(database, pluginConfig);
        preferences = new PreferenceCache(this, settingsRepository, pluginConfig, scheduler);
        roleRegistry = new RoleRegistry();
        freezeController = new FreezeController(this, scheduler);
        virtualEntities = new VirtualEntityManager();
        roomLabels = new RoomLabels(virtualEntities, scheduler);
        corpses = new CorpseManager(virtualEntities);
        visibility = new PlayerVisibility(this, scheduler);
        taskRegistry = new TaskRegistry();
        taskRegistry.register(new PasswordTask(messages));
        taskRegistry.register(new WiresTask(messages));
        taskRegistry.register(new SequenceTask(messages));
        taskRegistry.register(new DataTransferTask());
        taskRegistry.register(new SwipeTask(messages));
        taskRegistry.register(new ManifoldTask(messages));
        taskRegistry.register(new ShieldsTask(messages));
        taskRegistry.register(new SampleTask(messages));
        taskRegistry.register(new DivertPowerTask(messages));
        taskRegistry.register(new ScanTask());
        taskRegistry.register(new AsteroidTask(messages));
        taskRegistry.register(new HeadingTask(messages));
        taskRegistry.register(new CourseTask(messages));
        taskRegistry.register(new WasteTask(messages));
        taskRegistry.register(new RefuelTask(messages));
        taskRegistry.register(new VentCleaningTask(messages));
        taskClickRegistry = new TaskClickRegistry();
        ventClickRegistry = new top.arcmc.amongus.vent.VentClickRegistry();
        gameManager = new GameManager(this, pluginConfig, messages, scheduler, preferences,
                freezeController, roleRegistry, corpses, visibility,
                taskRegistry, taskClickRegistry, virtualEntities, ventClickRegistry);
        playerStateResetter = new PlayerStateResetter(this, gameManager, scheduler, matchRepository);
        scheduler.runGlobalTimer(playerStateResetter::retryPendingRecoveries, 20L, 20L * 60L);

        if (pluginConfig.chatMode().equals("PLAIN")) {
            chatService = new PlainChatService(this, pluginConfig, messages, gameManager, scheduler);
        } else {
            TrChatHook hook = new TrChatHook(this, pluginConfig, messages, gameManager, scheduler);
            hook.enable();
            chatService = hook;
        }
        getLogger().info("聊天模式: " + chatService.mode());

        if (PacketEvents.getAPI().isInitialized()) {
            var rangeGuard = new EntityRangeGuard(this, gameManager, scheduler);
            Bukkit.getPluginManager().registerEvents(rangeGuard, this);
            packetListenerRegistration = PacketEvents.getAPI().getEventManager().registerListener(
                    new AmongusPacketListener(corpses, taskClickRegistry, ventClickRegistry,
                            gameManager, scheduler, rangeGuard),
                    PacketListenerPriority.NORMAL);
            nametagListenerRegistration = PacketEvents.getAPI().getEventManager().registerListener(
                    nametagHider, PacketListenerPriority.NORMAL);
        } else {
            getLogger().severe("PacketEvents 尚未初始化，尸体/任务点交互将不可用。");
        }

        Bukkit.getPluginManager().registerEvents(roomLabels, this);
        int loaded = loadMaps();
        mainMenu = new MainMenuGui(this, gameManager, messages, scheduler, pluginConfig);
        settingsGui = new SettingsGui(this, gameManager, messages, pluginConfig, preferences, scheduler, roleRegistry);
        roleSettingsGui = new RoleSettingsGui(gameManager, messages, roleRegistry, scheduler, preferences);

        mainMenu.setSettingsGui(settingsGui);
        settingsGui.setMainMenu(mainMenu);
        settingsGui.setRoleSettingsGui(roleSettingsGui);
        roleSettingsGui.setSettingsGui(settingsGui);

        Bukkit.getPluginManager().registerEvents(new GuiListener(mainMenu, settingsGui, roleSettingsGui), this);
        Bukkit.getPluginManager().registerEvents(
                new PlayerConnectionListener(gameManager, mainMenu, preferences, chatService, playerStateResetter), this);
        Bukkit.getPluginManager().registerEvents(new ChatListener(chatService), this);
        Bukkit.getPluginManager().registerEvents(new ChatCommandGuard(chatService), this);
        Bukkit.getPluginManager().registerEvents(new FreezeListener(freezeController, messages), this);
        Bukkit.getPluginManager().registerEvents(new MatchCommandGuard(gameManager, pluginConfig, messages), this);
        Bukkit.getPluginManager().registerEvents(new ProtectionListener(gameManager), this);
        Bukkit.getPluginManager().registerEvents(new GameInteractListener(gameManager), this);
        Bukkit.getPluginManager().registerEvents(
                new top.arcmc.amongus.listener.XaeroGuard(pluginConfig, scheduler), this);

        DebugCommand debug = new DebugCommand(this, gameManager, messages);
        AmongusCommand command = new AmongusCommand(this, gameManager, mainMenu, messages, debug);
        PluginCommand pluginCommand = getCommand("amongus");
        if (pluginCommand == null) {
            getLogger().severe("plugin.yml 中没有注册 amongus 命令！");
        } else {
            pluginCommand.setExecutor(command);
            pluginCommand.setTabCompleter(command);
        }

        getLogger().info("AmongUs 已启用 | 调度器=" + scheduler.name() + " | 地图=" + loaded
                + " | 版本=" + getPluginMeta().getVersion());
    }

    public top.arcmc.amongus.game.NametagHider nametagHider() {
        return nametagHider;
    }

    private int loadMaps() {
        var maps = mapConfigLoader.loadAll();
        int count = gameManager.loadMaps(maps);
        roomLabels.refresh(maps);
        return count;
    }

    /**
     * 只重载 config.yml（含 messages）。对局进行中也可以安全调用。
     */
    public void reloadConfigAndMessages() {
        pluginConfig.reload();
        messages.reload();
    }

    /**
     * 重载 maps/ 下的地图配置，并保留等待阶段的排队玩家。
     *
     * @return 加载的地图数量；有进行中对局时返回 -1。
     */
    public int reloadMaps() {
        if (gameManager.hasActiveGames()) {
            return -1;
        }
        if (mainMenu != null) {
            mainMenu.shutdown();
        }
        return loadMaps();
    }

    /**
     * 重载 config.yml、messages 与 maps/。
     *
     * @return 加载的地图数量；有进行中对局时返回 -1。
     */
    public int reloadAll() {
        if (gameManager.hasActiveGames()) {
            return -1;
        }
        reloadConfigAndMessages();
        return reloadMaps();
    }

    @Override
    public void onDisable() {
        if (nametagHider != null) {
            nametagHider.showAll();
        }
        if (mainMenu != null) {
            mainMenu.shutdown();
        }
        if (gameManager != null) {
            gameManager.shutdown();
        }
        if (chatService != null) {
            chatService.disable();
        }
        if (freezeController != null) {
            freezeController.clearAll();
        }
        if (packetListenerRegistration != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(packetListenerRegistration);
            packetListenerRegistration = null;
        }
        if (nametagListenerRegistration != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(nametagListenerRegistration);
            nametagListenerRegistration = null;
        }
        if (corpses != null) {
            corpses.clearAll();
        }
        if (taskClickRegistry != null) {
            taskClickRegistry.clear();
        }
        if (roomLabels != null) {
            roomLabels.clear();
        }
        if (virtualEntities != null) {
            virtualEntities.destroyAll();
        }
        if (preferences != null) {
            preferences.close();
        }
        if (database != null) {
            database.close();
        }
        getLogger().info("AmongUs 已关闭并清理。");
    }

    public PluginConfig pluginConfig() {
        return pluginConfig;
    }

    public Messages messages() {
        return messages;
    }

    public SchedulerAdapter scheduler() {
        return scheduler;
    }

    public GameManager gameManager() {
        return gameManager;
    }

    public MatchRepository matchRepository() {
        return matchRepository;
    }

    public PlayerStateResetter playerStateResetter() {
        return playerStateResetter;
    }

    public MapConfigLoader mapConfigLoader() {
        return mapConfigLoader;
    }

    public MainMenuGui mainMenu() {
        return mainMenu;
    }

    public PreferenceCache preferences() {
        return preferences;
    }

    public Database database() {
        return database;
    }

    public RoleRegistry roleRegistry() {
        return roleRegistry;
    }

    public FreezeController freezeController() {
        return freezeController;
    }

    public SettingsGui settingsGui() {
        return settingsGui;
    }

    public RoleSettingsGui roleSettingsGui() {
        return roleSettingsGui;
    }

    public CorpseManager corpses() {
        return corpses;
    }

    public VirtualEntityManager virtualEntities() {
        return virtualEntities;
    }

    public TaskRegistry taskRegistry() {
        return taskRegistry;
    }

    public TaskClickRegistry taskClicks() {
        return taskClickRegistry;
    }

    public ChatService chatService() {
        return chatService;
    }
}
