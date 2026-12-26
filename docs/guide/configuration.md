# 全局配置

[← 项目首页](../../README.md) · [文档导航](README.md)

## 目录

```text
plugins/amongus/
├─ config.yml            # 全局配置 + 文本；不包含地图
├─ amongus.db            # SQLite（自动创建）
└─ maps/
   ├─ example.yml        # 首次启动自动生成
   └─ test.yml           # 测试服地图
```

## config.yml 主要节点

- `min-players`、`start-countdown-seconds`、`host-vote-duration-seconds`、`reconnect-grace-seconds`
- `waiting-countdown-seconds`（默认 600 秒）、`waiting-auto-start`（默认 true）
- `match-record-retention-days`（默认 30 天；对局/玩家/背包快照保留期）
- `match.blocked-commands` 配置对局内的命令黑名单，存活玩家和死者发送命中命令时都会收到拒绝提示。写 `tp` 即可拦截 `/tp 玩家` 和 `/minecraft:tp 玩家`，别名如 `teleport` 需分别列出。大厅、排队和控制台不受此列表影响。改完用 `/amongus reload config` 生效，设为 `[]` 可关闭。
- `ghost-guard`: `interval-ticks`、`dead`、`alive`
- `world-border`: `enabled`、`warning-distance`、`show-dead`
- `highlight`: `mode`（GLOW/PARTICLE/BOTH/NONE）、`distance`、`particle-beam`
- `scoreboard.enabled`、`actionbar-guide.enabled`
- `task-menu-open-sounds.<任务类型ID>` 配置各任务菜单的打开音效。`task-menu-open-sound` 提供兜底音效，`sabotage-menu-open-sound` 单独配置伪装者破坏菜单。`id` 可填写原版或资源包音效，`volume: 0` 可单独静音。
- `dead-task`: `mode`（AUTO/GUI/STAND）、`stand-seconds`（全局默认 10 秒；地图可用 `dead-task.stand-seconds` 覆盖）
- `tasks.data-transfer-seconds`（全局下载/上传读条秒数；地图可用 `tasks.data-transfer-seconds` 覆盖，任务点可用 `wait-seconds` 覆盖）
- `chat` 配置聊天模式（AUTO/TRCHAT/PLAIN）、频道名、权限、`alive-scope-only`、`alive-only-in-meeting` 和命令拦截列表。
- `database` 选择SQLite或MySQL，详见[数据库与状态恢复](database.md)。
- `defaults.room`: 房间默认设置与“恢复默认”值
- `messages`: 全部可编辑文本（MiniMessage），包括 `task.*` / `meeting.*` / `chat.*`

## 音效配置速查

以下为全局配置。每项支持 `id` 和 `volume`，音量0静音；自定义资源包音效由客户端资源包提供。

| 用途 | 配置节点 |
|---|---|
| 成功入场 | `game-entry-sound` |
| 进入、离开管道 | `vent-entry-sound`、`vent-exit-sound` |
| 打开俯视地图 | `map-open-sound` |
| 守护天使挡刀破盾，仅天使、被守护者和出刀者听到 | `guardian-shield-break-sound`，默认 `minecraft:item.shield.break` |
| 变形成功 | `shapeshifter-sounds.transform`，默认 `minecraft:entity.evoker.prepare_summon` |
| 主动还原、到期还原 | `shapeshifter-sounds.revert`，默认 `minecraft:entity.illusioner.mirror_move` |
| 任务菜单兜底 / 按类型独立设置 | `task-menu-open-sound`、`task-menu-open-sounds.<类型ID>` |
| 上传/下载进度界面 | `task-menu-open-sounds.data_transfer` |
| 伪装者破坏菜单 | `sabotage-menu-open-sound` |
| 会议启动 | `meeting-start-sound` |
| 胜利、失败 | `game-end-sounds.win`、`game-end-sounds.lose` |

地图级破坏、关门等音效见[地图制作](maps.md)，全部默认值和注释见[默认config.yml](../../src/main/resources/config.yml)。

下载/上传GUI文字在 `messages.task.data-transfer`；开图标记和操作文字在 `messages.map-view`。修改后可使用 `/amongus reload config`。

### 变形者默认值

下列片段按同名键合并到全局 `config.yml`。已有房主偏好优先，缺失字段沿用配置值。前三个前后摇参数全服共用，支持小数。变形前摇由房间读条控制。

```yaml
shapeshifter-timing:
  transform-recovery-seconds: 0.5  # 变形后摇，计入变形时间
  revert-windup-seconds: 0.5       # 还原前摇，主动解除也生效
  revert-recovery-seconds: 0.5     # 还原后摇，计入技能冷却
defaults:
  room:
    roles:
      shapeshifter:
        count: 1             # 上限 0~99，受实际伪装者人数限制
        probability: 100     # 每个名额独立抽取，0~100%
        duration-seconds: 20 # 持续 1~300 秒
        cooldown-seconds: 30 # 还原后冷却 0~300 秒
        cast-seconds: 2      # 变形前摇 0~300 秒，0 为瞬发
```
