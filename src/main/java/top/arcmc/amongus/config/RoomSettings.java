package top.arcmc.amongus.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 单个房间的设置。
 *
 * 所有字段都有合法范围；从配置文件或 JSON 读取后会经过 sanitized()，
 * 非法/缺失值逐个回退默认值，不抛异常。
 */
public final class RoomSettings {

    public static final double DEFAULT_MOVE_SPEED = 0.13D;
    public static final double DEFAULT_KILL_RANGE = 2.5D;
    public static final int DEFAULT_KILL_COOLDOWN = 25;
    public static final int DEFAULT_MEETING_DURATION = 30;
    public static final int DEFAULT_MEETING_STARTUP_COOLDOWN = 15;
    public static final int DEFAULT_EMERGENCY_MEETING_LIMIT = 1;
    public static final boolean DEFAULT_PUBLIC_VOTE_TARGETS = false;
    public static final int MAX_EMERGENCY_MEETING_LIMIT = 9;
    public static final int DEFAULT_IMPOSTOR_MAX = 1;
    public static final int DEFAULT_TASK_COMMON = 1;
    public static final int DEFAULT_TASK_SHORT = 2;
    public static final int DEFAULT_TASK_LONG = 1;
    // 单个分类（公共/短/长）的任务数上限，仅用于防止误输入过大；不再限制三类之和。
    public static final int MAX_TASKS_PER_POOL = 99;
    public static final ProgressMode DEFAULT_PROGRESS_MODE = ProgressMode.ALWAYS;
    public static final boolean DEFAULT_DEAD_TASKS = true;
    // 死者自动等待读秒做任务；关闭后改为临时冒险模式手动做 GUI 任务。
    public static final boolean DEFAULT_DEAD_TASK_AUTO = true;
    // 任务可视化：做任务时是否在玩家周身显示粒子特效。
    public static final boolean DEFAULT_TASK_VISUAL = true;
    public static final int MAX_ROLE_COUNT = 99;
    private static final RoleAllocation UNCONFIGURED_ROLE = new RoleAllocation(0, 100);
    private static final Map<String, RoleAllocation> DEFAULT_ROLES = Map.of(
            "loudmouth", new RoleAllocation(1, 50),
            "shapeshifter", new RoleAllocation(1, 100),
            "guardian-angel", new RoleAllocation(1, 100));

    public record RoleAllocation(int count, int probability) {
        public RoleAllocation {
            count = clamp(count, 0, MAX_ROLE_COUNT);
            probability = clamp(probability, 0, 100);
        }
    }

    public record GuardianTiming(int cooldownSeconds, int shieldSeconds) {
        public static final GuardianTiming DEFAULT = new GuardianTiming(35, 10);
        public static final int MAX_SECONDS = 300;

        public GuardianTiming {
            cooldownSeconds = clamp(cooldownSeconds, 0, MAX_SECONDS);
            shieldSeconds = clamp(shieldSeconds, 1, MAX_SECONDS);
        }
    }

    public record ShiftTiming(int durationSeconds, int cooldownSeconds, int castSeconds) {
        public static final ShiftTiming DEFAULT = new ShiftTiming(20, 30, 2);
        public static final int MAX_SECONDS = 300;

        public ShiftTiming {
            durationSeconds = clamp(durationSeconds, 1, MAX_SECONDS);
            cooldownSeconds = clamp(cooldownSeconds, 0, MAX_SECONDS);
            castSeconds = clamp(castSeconds, 0, MAX_SECONDS);
        }
    }

    private final ShiftTiming shiftTiming;
    private final GuardianTiming guardianTiming;
    private final double moveSpeed;
    private final double killRange;
    private final int killCooldown;
    private final int meetingDuration;
    private final int meetingStartupCooldown;
    private final int emergencyMeetingLimit;
    private final boolean publicVoteTargets;
    private final int impostorMax;
    private final int taskCommon;
    private final int taskShort;
    private final int taskLong;
    private final ProgressMode progressMode;
    private final boolean deadTasks;
    private final boolean deadTaskAuto;
    private final boolean taskVisual;
    private final Map<String, RoleAllocation> roleAllocations;

    public RoomSettings(double moveSpeed,
                        double killRange,
                        int killCooldown,
                        int meetingDuration,
                        int meetingStartupCooldown,
                        int impostorMax,
                        int taskCommon,
                        int taskShort,
                        int taskLong,
                        ProgressMode progressMode,
                        boolean deadTasks,
                        boolean deadTaskAuto,
                        boolean taskVisual) {
        this(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown, impostorMax,
                taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual,
                DEFAULT_EMERGENCY_MEETING_LIMIT, DEFAULT_PUBLIC_VOTE_TARGETS, DEFAULT_ROLES, GuardianTiming.DEFAULT, ShiftTiming.DEFAULT);
    }

    private RoomSettings(double moveSpeed, double killRange, int killCooldown, int meetingDuration,
                         int meetingStartupCooldown, int impostorMax, int taskCommon, int taskShort, int taskLong,
                         ProgressMode progressMode, boolean deadTasks, boolean deadTaskAuto, boolean taskVisual,
                         int emergencyMeetingLimit, boolean publicVoteTargets, Map<String, RoleAllocation> roleAllocations,
                         GuardianTiming guardianTiming, ShiftTiming shiftTiming) {
        this.shiftTiming = shiftTiming;
        this.guardianTiming = guardianTiming;
        this.moveSpeed = moveSpeed;
        this.killRange = killRange;
        this.killCooldown = killCooldown;
        this.meetingDuration = meetingDuration;
        this.meetingStartupCooldown = meetingStartupCooldown;
        this.emergencyMeetingLimit = emergencyMeetingLimit;
        this.publicVoteTargets = publicVoteTargets;
        this.impostorMax = impostorMax;
        this.taskCommon = taskCommon;
        this.taskShort = taskShort;
        this.taskLong = taskLong;
        this.progressMode = progressMode;
        this.deadTasks = deadTasks;
        this.deadTaskAuto = deadTaskAuto;
        this.taskVisual = taskVisual;
        this.roleAllocations = Map.copyOf(roleAllocations);
    }

    public static RoomSettings defaults() {
        return new RoomSettings(
                DEFAULT_MOVE_SPEED,
                DEFAULT_KILL_RANGE,
                DEFAULT_KILL_COOLDOWN,
                DEFAULT_MEETING_DURATION,
                DEFAULT_MEETING_STARTUP_COOLDOWN,
                DEFAULT_IMPOSTOR_MAX,
                DEFAULT_TASK_COMMON,
                DEFAULT_TASK_SHORT,
                DEFAULT_TASK_LONG,
                DEFAULT_PROGRESS_MODE,
                DEFAULT_DEAD_TASKS,
                DEFAULT_DEAD_TASK_AUTO,
                DEFAULT_TASK_VISUAL
        ).sanitized();
    }

    public static RoomSettings fromConfig(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        return new RoomSettings(
                section.getDouble("move-speed", DEFAULT_MOVE_SPEED),
                section.getDouble("kill-range", DEFAULT_KILL_RANGE),
                section.getInt("kill-cooldown", DEFAULT_KILL_COOLDOWN),
                section.getInt("meeting-duration", DEFAULT_MEETING_DURATION),
                section.getInt("meeting-startup-cooldown", DEFAULT_MEETING_STARTUP_COOLDOWN),
                section.getInt("impostor-max", DEFAULT_IMPOSTOR_MAX),
                section.getInt("task-common", DEFAULT_TASK_COMMON),
                section.getInt("task-short", DEFAULT_TASK_SHORT),
                section.getInt("task-long", DEFAULT_TASK_LONG),
                ProgressMode.parse(section.getString("progress-mode"), DEFAULT_PROGRESS_MODE),
                section.getBoolean("dead-tasks", DEFAULT_DEAD_TASKS),
                section.getBoolean("dead-task-auto", DEFAULT_DEAD_TASK_AUTO),
                section.getBoolean("task-visual", DEFAULT_TASK_VISUAL),
                section.getInt("emergency-meeting-limit", DEFAULT_EMERGENCY_MEETING_LIMIT),
                section.getBoolean("public-vote-targets", DEFAULT_PUBLIC_VOTE_TARGETS),
                readRoleConfig(section.getConfigurationSection("roles")),
                new GuardianTiming(
                        section.getInt("roles.guardian-angel.cooldown-seconds", GuardianTiming.DEFAULT.cooldownSeconds()),
                        section.getInt("roles.guardian-angel.shield-seconds", GuardianTiming.DEFAULT.shieldSeconds())),
                new ShiftTiming(
                        section.getInt("roles.shapeshifter.duration-seconds", ShiftTiming.DEFAULT.durationSeconds()),
                        section.getInt("roles.shapeshifter.cooldown-seconds", ShiftTiming.DEFAULT.cooldownSeconds()),
                        section.getInt("roles.shapeshifter.cast-seconds", ShiftTiming.DEFAULT.castSeconds()))
        ).sanitized();
    }

    public static RoomSettings fromJson(String json, RoomSettings fallback) {
        if (fallback == null) {
            fallback = defaults();
        }
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            JsonElement element = JsonParser.parseString(json);
            if (!element.isJsonObject()) {
                return fallback;
            }
            JsonObject object = element.getAsJsonObject();
            return new RoomSettings(
                    readDouble(object, "moveSpeed", fallback.moveSpeed),
                    readDouble(object, "killRange", fallback.killRange),
                    readInt(object, "killCooldown", fallback.killCooldown),
                    readInt(object, "meetingDuration", fallback.meetingDuration),
                    readInt(object, "meetingStartupCooldown", fallback.meetingStartupCooldown),
                    readInt(object, "impostorMax", fallback.impostorMax),
                    readInt(object, "taskCommon", fallback.taskCommon),
                    readInt(object, "taskShort", fallback.taskShort),
                    readInt(object, "taskLong", fallback.taskLong),
                    ProgressMode.parse(readString(object, "progressMode", fallback.progressMode.name()), fallback.progressMode),
                    readBoolean(object, "deadTasks", fallback.deadTasks),
                    readBoolean(object, "deadTaskAuto", fallback.deadTaskAuto),
                    readBoolean(object, "taskVisual", fallback.taskVisual),
                    readInt(object, "emergencyMeetingLimit", fallback.emergencyMeetingLimit),
                    readBoolean(object, "publicVoteTargets", fallback.publicVoteTargets),
                    readRoleJson(object.get("roles"), fallback.roleAllocations),
                    readGuardianTiming(object.get("roles"), fallback.guardianTiming),
                    readShiftTiming(object.get("roles"), fallback.shiftTiming)
            ).sanitized();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    /**
     * 逐字段夹取到合法范围，并保证任务总数不超过上限。
     */
    public RoomSettings sanitized() {
        double speed = clamp(moveSpeed, 0.05D, 0.4D);
        double range = clamp(killRange, 1.0D, 10.0D);
        int kill = clamp(killCooldown, 5, 120);
        int meeting = clamp(meetingDuration, 10, 300);
        int startup = clamp(meetingStartupCooldown, 0, 300);
        int impostors = clamp(impostorMax, 1, 4);
        // 三类任务各自独立，不再限制总数；实际分配受地图可用任务点数量限制。
        int common = clamp(taskCommon, 0, MAX_TASKS_PER_POOL);
        int shortTasks = clamp(taskShort, 0, MAX_TASKS_PER_POOL);
        int longTasks = clamp(taskLong, 0, MAX_TASKS_PER_POOL);

        return new RoomSettings(speed, range, kill, meeting, startup, impostors,
                common, shortTasks, longTasks,
                progressMode == null ? DEFAULT_PROGRESS_MODE : progressMode,
                deadTasks, deadTaskAuto, taskVisual,
                clamp(emergencyMeetingLimit, 0, MAX_EMERGENCY_MEETING_LIMIT), publicVoteTargets, roleAllocations, guardianTiming, shiftTiming);
    }

    public int totalTasksPerPlayer() {
        return taskCommon + taskShort + taskLong;
    }

    public JsonObject toJson() {
        JsonObject object = new JsonObject();
        object.addProperty("moveSpeed", moveSpeed);
        object.addProperty("killRange", killRange);
        object.addProperty("killCooldown", killCooldown);
        object.addProperty("meetingDuration", meetingDuration);
        object.addProperty("meetingStartupCooldown", meetingStartupCooldown);
        object.addProperty("emergencyMeetingLimit", emergencyMeetingLimit);
        object.addProperty("publicVoteTargets", publicVoteTargets);
        object.addProperty("impostorMax", impostorMax);
        object.addProperty("taskCommon", taskCommon);
        object.addProperty("taskShort", taskShort);
        object.addProperty("taskLong", taskLong);
        object.addProperty("progressMode", progressMode.name());
        object.addProperty("deadTasks", deadTasks);
        object.addProperty("deadTaskAuto", deadTaskAuto);
        object.addProperty("taskVisual", taskVisual);
        JsonObject roles = new JsonObject();
        new TreeMap<>(roleAllocations).forEach((id, allocation) -> {
            JsonObject role = new JsonObject();
            role.addProperty("count", allocation.count());
            role.addProperty("probability", allocation.probability());
            if ("guardian-angel".equals(id)) {
                role.addProperty("cooldownSeconds", guardianTiming.cooldownSeconds());
                role.addProperty("shieldSeconds", guardianTiming.shieldSeconds());
            } else if ("shapeshifter".equals(id)) {
                role.addProperty("durationSeconds", shiftTiming.durationSeconds());
                role.addProperty("cooldownSeconds", shiftTiming.cooldownSeconds());
                role.addProperty("castSeconds", shiftTiming.castSeconds());
            }
            roles.add(id, role);
        });
        object.add("roles", roles);
        return object;
    }

    public String toJsonString() {
        return toJson().toString();
    }

    public double moveSpeed() {
        return moveSpeed;
    }

    public double killRange() {
        return killRange;
    }

    public int killCooldown() {
        return killCooldown;
    }

    public int meetingDuration() {
        return meetingDuration;
    }

    public int meetingStartupCooldown() {
        return meetingStartupCooldown;
    }

    public int emergencyMeetingLimit() {
        return emergencyMeetingLimit;
    }

    public boolean publicVoteTargets() {
        return publicVoteTargets;
    }

    public int impostorMax() {
        return impostorMax;
    }

    public int taskCommon() {
        return taskCommon;
    }

    public int taskShort() {
        return taskShort;
    }

    public int taskLong() {
        return taskLong;
    }

    public ProgressMode progressMode() {
        return progressMode;
    }

    public boolean deadTasks() {
        return deadTasks;
    }

    public boolean taskVisual() {
        return taskVisual;
    }

    public boolean deadTaskAuto() {
        return deadTaskAuto;
    }

    public ShiftTiming shiftTiming() {
        return shiftTiming;
    }

    public RoomSettings withShiftTiming(ShiftTiming timing) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual,
                emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, timing);
    }

    public GuardianTiming guardianTiming() {
        return guardianTiming;
    }

    public RoomSettings withGuardianTiming(GuardianTiming timing) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual,
                emergencyMeetingLimit, publicVoteTargets, roleAllocations, timing, shiftTiming);
    }

    public RoleAllocation roleAllocation(String id) {
        return roleAllocations.getOrDefault(id, UNCONFIGURED_ROLE);
    }

    public RoomSettings withRoleAllocation(String id, RoleAllocation allocation) {
        Map<String, RoleAllocation> updated = new HashMap<>(roleAllocations);
        updated.put(id, allocation);
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual,
                emergencyMeetingLimit, publicVoteTargets, updated, guardianTiming, shiftTiming);
    }

    public RoomSettings withMoveSpeed(double value) {
        return new RoomSettings(value, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withKillRange(double value) {
        return new RoomSettings(moveSpeed, value, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withKillCooldown(int value) {
        return new RoomSettings(moveSpeed, killRange, value, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withMeetingDuration(int value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, value, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withMeetingStartupCooldown(int value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, value,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withEmergencyMeetingLimit(int value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual,
                value, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withPublicVoteTargets(boolean value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual,
                emergencyMeetingLimit, value, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withImpostorMax(int value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                value, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withTasks(int common, int shortTasks, int longTasks) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, common, shortTasks, longTasks, progressMode, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withProgressMode(ProgressMode value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, value, deadTasks, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withDeadTasks(boolean value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, value, deadTaskAuto, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withTaskVisual(boolean value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, deadTaskAuto, value, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    public RoomSettings withDeadTaskAuto(boolean value) {
        return new RoomSettings(moveSpeed, killRange, killCooldown, meetingDuration, meetingStartupCooldown,
                impostorMax, taskCommon, taskShort, taskLong, progressMode, deadTasks, value, taskVisual, emergencyMeetingLimit, publicVoteTargets, roleAllocations, guardianTiming, shiftTiming).sanitized();
    }

    private static Map<String, RoleAllocation> readRoleConfig(ConfigurationSection section) {
        if (section == null) {
            return DEFAULT_ROLES;
        }
        Map<String, RoleAllocation> result = new HashMap<>(DEFAULT_ROLES);
        for (String id : section.getKeys(false)) {
            ConfigurationSection role = section.getConfigurationSection(id);
            if (role != null) {
                RoleAllocation fallback = result.getOrDefault(id, UNCONFIGURED_ROLE);
                result.put(id, new RoleAllocation(role.getInt("count", fallback.count()),
                        role.getInt("probability", fallback.probability())));
            }
        }
        return result;
    }

    private static ShiftTiming readShiftTiming(JsonElement roles, ShiftTiming fallback) {
        if (roles == null || !roles.isJsonObject()) return fallback;
        JsonElement value = roles.getAsJsonObject().get("shapeshifter");
        if (value == null || !value.isJsonObject()) return fallback;
        JsonObject role = value.getAsJsonObject();
        return new ShiftTiming(readInt(role, "durationSeconds", fallback.durationSeconds()),
                readInt(role, "cooldownSeconds", fallback.cooldownSeconds()),
                readInt(role, "castSeconds", fallback.castSeconds()));
    }

    private static GuardianTiming readGuardianTiming(JsonElement roles, GuardianTiming fallback) {
        if (roles == null || !roles.isJsonObject()) return fallback;
        JsonElement value = roles.getAsJsonObject().get("guardian-angel");
        if (value == null || !value.isJsonObject()) return fallback;
        JsonObject role = value.getAsJsonObject();
        return new GuardianTiming(readInt(role, "cooldownSeconds", fallback.cooldownSeconds()),
                readInt(role, "shieldSeconds", fallback.shieldSeconds()));
    }

    private static Map<String, RoleAllocation> readRoleJson(JsonElement value, Map<String, RoleAllocation> fallback) {
        if (value == null || !value.isJsonObject()) {
            return fallback;
        }
        Map<String, RoleAllocation> result = new HashMap<>(fallback);
        for (var entry : value.getAsJsonObject().entrySet()) {
            if (entry.getValue().isJsonObject()) {
                JsonObject role = entry.getValue().getAsJsonObject();
                RoleAllocation defaults = fallback.getOrDefault(entry.getKey(), UNCONFIGURED_ROLE);
                result.put(entry.getKey(), new RoleAllocation(readInt(role, "count", defaults.count()),
                        readInt(role, "probability", defaults.probability())));
            }
        }
        return result;
    }

    private static double clamp(double value, double min, double max) {
        if (!Double.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double readDouble(JsonObject object, String key, double fallback) {
        try {
            return object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsDouble() : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static int readInt(JsonObject object, String key, int fallback) {
        try {
            return object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsInt() : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static boolean readBoolean(JsonObject object, String key, boolean fallback) {
        try {
            return object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsBoolean() : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static String readString(JsonObject object, String key, String fallback) {
        try {
            return object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsString() : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
