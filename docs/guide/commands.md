# 命令与权限

[← 项目首页](../../README.md) · [文档导航](README.md)

## 玩家命令

| 命令 | 说明 |
|---|---|
| `/amongus` 或 `/au` `/amg` | 打开选图菜单 |
| `/amongus leave` | 取消排队 / 离开对局 |
| `/amongus status [地图]` | 查看房间状态 |
| `/amongus tasks` | 查看任务列表 |
| `/amongus votehost <玩家>` | 发起换房主投票 |
| `/amongus vote <yes|no>` | 投票 |
| `/amongus help` | 帮助 |
| `/amongus reload [all\|config\|maps]` | 管理员：热重载配置 / 消息 / 地图 |
| `/amongus debug ...` | 管理员调试 |

## 热重载

- `/amongus reload`（权限 `amongus.admin`）：重载 `config.yml`、其中的 `messages` 以及 `maps/*.yml`，重建房间并**保留等待阶段的排队玩家、房主与房间设置**。
- `/amongus reload config`：只刷新配置与消息，对局进行中也可用。
- `/amongus reload maps`：只重载地图（对局进行中会被拒绝）。
- 对局进行中执行 `/amongus reload` 时只刷新配置与消息，地图部分会跳过并提示。
- 修改Java代码或替换JAR后必须完整停服重启；不要用PlugManX等工具热重载，原因见[排错与限制](troubleshooting.md)。

## 主要 debug 子命令

- `status` / `list` / `release <地图>` / `reload` / `forcestart [地图]` / `forceend`
- `join <玩家> <地图>` / `leave <玩家>` / `menu <玩家>`
- `players [地图]` / `playerinfo <玩家>` / `entities`
- `settings <地图>` / `setting <玩家> <键> <值>`
- `kill <玩家>` / `corpse <地图>` / `visibility <死者>`
- `meeting <玩家>` / `report <玩家>` / `vote <玩家> <目标|skip>`
- `tasks <玩家>` / `complete <玩家> <任务ID|all>` / `resettasks <玩家>` / `opentask <玩家> [任务ID|first]` / `taskclick <玩家> <槽位>` / `taskinfo <玩家>` / `deadstand <玩家>`
- `chatinfo <玩家>` / `chatguard <玩家> <命令>` / `chanjoin <玩家> <频道>` / `chatdead <玩家> <消息>` / `chatalive <玩家> <消息>`
- `resetplayer <玩家>`：把玩家移出当前对局并重置无敌/速度/重力/世界边界/失明等状态
- `role <玩家> <impostor|crewmate>`：直接修改进行中对局玩家的身份（同步切换击杀骨头、任务、管道高亮并重新判定胜负）

> 房主可在设置界面点击“恢复默认”重置偏好；也可用 `debug setting` 逐项覆盖，或停止服务器后删除 `amongus.db` 中对应 UUID 行。

## 权限

| 节点 | 默认 | 说明 |
|---|---|---|
| `amongus.play` | true | 参与玩法 |
| `amongus.admin` | op | 管理 |
| `amongus.debug` | op | 调试（继承 admin） |
| `amongus.channel.game` | false | **仅插件临时授予** |
| `amongus.channel.dead` | false | **仅插件临时授予** |

> 不要把两个频道权限通过权限组/LuckPerms 静态授予；频道权限只是辅助，安全边界在插件投递层。
