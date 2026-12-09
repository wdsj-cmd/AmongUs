# 数据库与状态恢复

[← 项目首页](../../README.md) · [文档导航](README.md)

## 连接配置

默认使用 `database.type: sqlite` 和 `database.file: amongus.db`。使用 MySQL 8.4 或更新版本时，先创建一个 `utf8mb4` 数据库，给插件账号该库的 `CREATE`、`SELECT`、`INSERT`、`UPDATE`、`DELETE` 权限。每个游戏服务端应使用独立的数据库，因为插件重启时会将该库里的未结束对局标记为异常结束。[MySQL Connector/J 兼容性说明](https://dev.mysql.com/doc/connector-j/en/connector-j-versions.html)

```yaml
database:
  type: mysql
  mysql:
    host: "127.0.0.1"
    port: 3306
    database: "amongus"
    username: "amongus"
    password: "替换成数据库账号密码"
    ssl-mode: "REQUIRED"
```

插件启动时会自动建表。`REQUIRED` 要求 TLS 加密。连接远程数据库且证书可由 Java 验证时，使用 `VERIFY_IDENTITY` 同时验证证书和主机名。修改数据库选项后重启游戏服务端。切换后会使用目标库中的记录，已有 SQLite 数据需要另行迁移。切换前请先结束对局并完成待恢复的背包处理。

## 数据表与恢复流程

以下为SQLite表结构示意。插件自动建表，使用MySQL时由对应后端创建，不必手工执行这段SQL。

```sql
CREATE TABLE player_settings (
  uuid TEXT PRIMARY KEY,
  settings_json TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE TABLE match_records (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  map_id TEXT NOT NULL,
  map_name TEXT NOT NULL,
  started_at INTEGER NOT NULL,
  ended_at INTEGER,
  status TEXT NOT NULL,          -- RUNNING / FINISHED / CRASHED
  winner TEXT,
  end_reason TEXT,
  player_count INTEGER NOT NULL
);

CREATE TABLE match_players (
  match_id INTEGER NOT NULL,
  uuid TEXT NOT NULL,
  name TEXT NOT NULL,
  role TEXT,
  faction TEXT,
  dead INTEGER NOT NULL DEFAULT 0,
  online INTEGER NOT NULL DEFAULT 1,
  tasks_done INTEGER NOT NULL DEFAULT 0,
  tasks_total INTEGER NOT NULL DEFAULT 0,
  result TEXT,                   -- WIN / LOSE / ABORTED
  restored INTEGER NOT NULL DEFAULT 0,
  joined_at INTEGER NOT NULL,
  left_at INTEGER,
  PRIMARY KEY(match_id, uuid)
);

CREATE TABLE inventory_snapshots (
  match_id INTEGER NOT NULL,
  uuid TEXT NOT NULL,
  name TEXT NOT NULL,
  inventory BLOB, armor BLOB, offhand BLOB, cursor BLOB,  -- cursor = 鼠标光标物品

  game_mode TEXT, world TEXT,
  x REAL, y REAL, z REAL, yaw REAL, pitch REAL,
  allow_flight INTEGER, flying INTEGER,
  health REAL, food INTEGER, saturation REAL,
  walk_speed REAL, fly_speed REAL,
  gravity INTEGER, invulnerable INTEGER,
  created_at INTEGER NOT NULL,
  restored INTEGER NOT NULL DEFAULT 0,
  restored_at INTEGER,
  PRIMARY KEY(match_id, uuid)
);
```

- 每局开始写 `match_records` + 所有参与者 `match_players`。
- 玩家进入对局前，背包/盔甲/副手/**鼠标光标物品**及基础状态序列化为 `inventory_snapshots`，随后关闭容器、清空光标并覆盖为对局道具。
- 光标物品不是背包槽位内容，单独保存；恢复时优先放回背包，背包满则掉落在玩家脚下，避免消失。
- 中途退出/掉线立即写 `online=0, left_at, tasks_done/total`，未重连也保留记录。
- 对局尚未结束时，断线重连按本局宽限和身份规则处理；对局已结束时按数据库中的参与记录恢复原背包。
- 对局结束后，在线玩家恢复快照并保存；离线玩家由后台恢复流程写入玩家存档。写入确认前保留待恢复记录，失败会重试，登录时仍有兜底。
- 服务器启动时把未结束的 `RUNNING` 局标记为 `CRASHED`，并保留玩家记录供未来比对。
- 历史记录按 `match-record-retention-days`（默认30天）清理；未完成恢复的背包快照保留，不会因历史记录过期而直接丢弃。
- 单线程 `AmongUs-DB` 执行器；WAL、busy_timeout。
- 玩家进入 `AsyncPlayerPreLoginEvent` 时异步预加载（最多等待 3 秒）；游戏逻辑只读缓存。
- 修改后 500ms~1s 合并写入；开局、房主离开时立即写。

## 玩家状态兜底

- 进服时先查询 `inventory_snapshots` 中该玩家最新的待恢复记录（`restored=0`或`2`）：
  - 有：恢复背包/盔甲/副手、游戏模式、位置、血量/饥饿、速度、重力/无敌，并标记已恢复
  - 无：延迟 1 tick 自动重置一次：
    - 解除无敌
    - 恢复重力
    - 重置移动速度/跳跃力到默认值
    - 清理失明/黑暗
    - 重置个人世界边界
    - 对“无敌 + 冒险/旁观”的对局残留切回生存模式
- 仍在对局的玩家由对局流程恢复身份和物品。对局结束后恢复开局前的快照。
- `/amongus debug resetplayer <玩家>` 会先彻底移出当前对局、恢复原始快照，再执行一次兜底重置。

---

恢复状态：0为待恢复；2表示离线背包已写入存档、仍待上线恢复其他状态；1为恢复完成。离线写入背包后，登录兜底仍负责剩余状态。
