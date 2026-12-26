# 开发与扩展

[← 项目首页](../../README.md) · [文档导航](README.md)

## 扩展职业 / 任务

## 职业

1. 实现 `top.arcmc.amongus.role.Role`（id、显示名、阵营、描述、`onAssign/onGameStart/onKill/onMeetingStart/onMeetingEnd/onDeath`）。
2. 在 `RoleRegistry` 构造函数中 `register(new YourRole())`。
3. `RoleRegistry.assignRoles` 按阵营和房间偏好分配开局职业。`assignedOnDeath()` 返回 true 的职业会跳过开局抽取，需另行接入死亡流程。守护天使可参考 `GuardianAngels`，按房间保存死后身份，保留玩家的原始阵营和职业。
4. 普通人职业的主动、被动技能统一检查 `GameRoom.roleWithActiveAbilities`。持续效果还需要在通讯故障、会议及对局结束时处理清理。

## 任务

当前支持在本仓库中编写并注册新的 Java 任务。地图加载器使用编译时的任务类型白名单，因此独立扩展插件即使调用了公开的 `taskRegistry().register(...)`，新 ID 也需要加入主插件的白名单，才能写进地图。

| 接口 | 用途 |
|---|---|
| [`Task`](../../src/main/java/top/arcmc/amongus/task/Task.java) | `id()` 返回全局唯一的任务类型 ID，`displayName()` 返回类型名称，`open(player, context)` 打开小游戏。地图任务列表使用各点的 `display-name`。 |
| [`TaskGui`](../../src/main/java/top/arcmc/amongus/gui/TaskGui.java) | 提供箱子界面的打开、点击和拖拽处理。实现 `size()`、`title()`、`populate()`、`handleClick()`。用 `putButton()` 放置带点击音效的按钮，通过 `refresh()` 更新当前菜单，在 `onClose()` 取消该菜单自己的计时器。 |
| [`TaskContext`](../../src/main/java/top/arcmc/amongus/task/TaskContext.java) | 提供玩家、房间、`messages()`、`scheduler()` 和本次分配的任务。通过 `task().currentPoint()` 取得当前坐标和任务点配置，通过 `task().step()` 区分阶段。 |

每种任务在注册表中复用同一个实例。把点击记录、随机题目等玩家状态放在每次打开时新建的 GUI 中。小游戏通过时调用 `context.advance()`，框架会推进到下一点，或在最后一步结算任务、更新列表和胜利进度。`context.complete()` 会直接完成整项任务，适合明确需要跳过中间阶段的场景。`Task.onComplete()` 和 `Task.onCancel()` 目前是预留方法，任务流程尚未调用它们。

### 示例任务「校准面板」

将下面的实现保存为 `src/main/java/top/arcmc/amongus/task/impl/AlignPanelTask.java`。玩家打开界面后点击绿色按钮，完成当前阶段。

```java
package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.game.GameState;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;

public final class AlignPanelTask implements Task {
    @Override
    public String id() {
        return "align_panel";
    }

    @Override
    public Component displayName() {
        return Component.text("校准面板");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new TaskGui(context.messages()) {
            @Override
            protected int size() {
                return 9;
            }

            @Override
            protected Component title(TaskContext session) {
                return Component.text(session.task().currentPoint().displayName());
            }

            @Override
            protected void populate(Inventory inventory, TaskContext session) {
                background(inventory, Material.GRAY_STAINED_GLASS_PANE);
                putButton(inventory, 4, ItemBuilder.of(Material.LIME_DYE)
                        .name(Component.text("确认校准")).build());
            }

            @Override
            public void handleClick(Player viewer, int slot, TaskContext session) {
                if (slot != 4) {
                    return;
                }
                var holder = viewer.getOpenInventory().getTopInventory().getHolder();
                // 下一拍再推进，避免在 InventoryClickEvent 内关闭界面。
                session.scheduler().runAtEntityLater(viewer, () -> {
                    if (viewer.isOnline() && session.room().state() == GameState.PLAYING
                            && viewer.getOpenInventory().getTopInventory().getHolder() == holder) {
                        session.advance();
                    }
                }, 1L);
            }
        }.open(player, context);
    }
}
```

1. 在 [`Amongus.onEnable()`](../../src/main/java/top/arcmc/amongus/Amongus.java) 导入 `AlignPanelTask` 并添加 `taskRegistry.register(new AlignPanelTask());`。
2. 在 [`MapConfigLoader.TASK_TYPES`](../../src/main/java/top/arcmc/amongus/map/MapConfigLoader.java) 加入 `"align_panel"`。推荐用小写字母和下划线命名，避免复用已有 ID，重复注册会覆盖前一个实现。
3. 在默认 `config.yml` 的 `task-menu-open-sounds.align_panel` 下填写这个任务的开菜单音效 `id` 和 `volume`。键名对应 `Task.id()`。
4. 在地图的 `tasks.points` 列表里加入下列任务组，按地图实际位置修改坐标。旧版的平铺写法也可用，只需给每个点单独写同一个 `type`。

```yaml
tasks:
  points:
    - type: align_panel
      points:
        - id: align_panel_single
          category: short
          area: "控制室"
          location: [1015, 100, 1020]
          display-name: "校准面板"
        - id: align_panel_start
          category: long
          area: "控制室"
          location: [1020, 100, 1020]
          display-name: "校准主面板"
          next-point: align_panel_end
        - id: align_panel_end
          category: long
          area: "电力室"
          location: [1030, 100, 1020]
          display-name: "确认远端面板"
```

每个任务点 ID 在地图内唯一。长任务由起点的类型选定 Java 实现，后续点继续使用这个实现，按 `step()` 或当前点 ID 实现不同玩法。每条链最多 16 段。使用 `gradle build` 重新打包并重启服务器。之后如果只调整地图，可在没有进行中对局时使用 `/amongus reload maps`。进入对局，走到任务点验证右键交互、阶段推进和最终计分。

### 站桩读条和计时

- 覆盖 `holdTask()` 并返回 `true` 可复用站桩读条。正常交互由框架直接启动读条，自动处理离开、取消和阶段推进。接口仍需实现 `open()`，可参考 [`ScanTask`](../../src/main/java/top/arcmc/amongus/task/impl/ScanTask.java)。自定义读条任务可在每个点设置 `wait-seconds`，未设置时沿用数据传输的默认秒数。
- GUI 若需要持续刷新，使用 `context.scheduler()` 的玩家实体调度，在 `TaskGui.onClose()` 清理该界面的调度句柄。需要在关掉窗口后继续计时，可参考 [`SampleTask`](../../src/main/java/top/arcmc/amongus/task/impl/SampleTask.java) 使用任务管理器保存当前点的计时状态。

### 任务开发变更记录

- 2026-11-30 起，每新增一个带菜单的 `Task.id()`，必须同步在默认 `config.yml` 加入独立的打开菜单音效。回归测试检查内置菜单任务是否都有配置。纯站桩读条任务没有打开菜单的步骤，沿用各自的读条反馈。

---

## Folia / Paper 线程说明

- 业务代码只调用 `SchedulerAdapter`；`Bukkit.getScheduler()` 仅出现在 `PaperScheduler` 内部。
- 玩家/实体/方块操作在实体调度器或区域调度器；跨区域传送使用 `teleportAsync`。
- GUI 打开/关闭/点击在玩家实体调度器；任务 GUI 点击处理在区域线程。
- `AsyncChatEvent` 在异步线程：只读写并发集合/缓存；`PermissionAttachment`、GameMode、背包等操作切回实体调度器。
- PacketEvents 入站（InteractEntity）在 netty 线程只做映射查找，随后切实体调度器。
- 数据库单线程执行器；异步线程不直接读写 Bukkit 对象。
- 幽灵越界、个人世界边界、任务高亮、BossBar、侧边栏均按上述线程模型执行。

---

## 目录结构（源码）

```text
src/main/java/top/arcmc/amongus/
├─ Amongus.java
├─ command/        AmongusCommand, DebugCommand
├─ config/         PluginConfig, Messages, RoomSettings, ProgressMode
├─ game/           GameManager, GameRoom, GameState, PlayerGameState, PlayerSnapshot,
│                  FreezeController, MeetingManager, GhostGuard, GameAttributes
├─ gui/            MainMenuGui, SettingsGui, RoleSettingsGui, VoteGui, TaskGui,
│                  GuiListener, GuiHolder, ItemBuilder
├─ hook/           ChatService, PlainChatService, TrChatHook
├─ listener/       PlayerConnectionListener, ChatListener, ChatCommandGuard,
│                  FreezeListener, ProtectionListener, GameInteractListener
├─ map/            AmongusMap, MapBounds, TaskPointConfig, MapConfigLoader
├─ packet/         PacketSender, PacketEffects, VirtualEntity(Manager), CorpseManager,
│                  PlayerVisibility, PlayerWorldBorder, PacketSidebar, PacketBossBar,
│                  AmongusPacketListener
├─ role/           Role, Faction, RoleContext, RoleRegistry, ImpostorRole, CrewmateRole
├─ scheduler/      SchedulerAdapter, FoliaScheduler, PaperScheduler, SchedulerFactory
├─ storage/        Database, SettingsRepository, PreferenceCache
├─ task/           Task, TaskCategory, TaskPoint, AssignedTask, TaskContext,
│                  TaskRegistry, TaskManager, TaskClickRegistry, TaskPointDisplay,
│                  TaskGuide, impl/{Password,Wires,Sequence,DataTransfer}Task
└─ util/           Text, Keys, Heads
```

---

任务GUI可覆盖onOpened(player,context)返回boolean，在库存打开被接受后再启动计时；返回false会关闭。下载/上传界面参考DataTransferGui，关闭事件只取消自己的计时器，不再次关闭同一库存；外部中断才主动关闭匹配界面。
