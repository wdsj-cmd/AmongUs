# 测试与验收记录

[← 项目首页](../../README.md) · [文档导航](README.md)

## 当前验证概况

2026-12-26 发布的 v1.0.4 使用同一份正式 JAR，在下表 7 种环境中各通过 92 项检查。新增回归覆盖变形者与守护天使的分配、房主设置持久化、变形前后摇、皮肤数据和痕迹清理，以及护盾破碎后的个人冷却和队友补刀。

本轮使用模拟玩家，皮肤渲染、TAB 联动、假体和音效仍需真人客户端验收。详见[版本报告](../releases/v1.0.4.md)。

## v1.0.3 兼容基线

2026-12-13 向下兼容验证使用同一份 Java 21 字节码 JAR，编译基线为 Paper API 1.21.10。以下每次运行均完成 87 个成功标记，并检查启动及异步回归日志中的异常：

| 服务端 | Java | 回归 |
|---|---|---|
| Leaves 1.21.10 | 21 | 87 项 |
| Lophine 1.21.11 | 21、25 | 各 87 项 |
| Lophine 26.1.2 | 25 | 87 项 |
| Lophine 26.2 | 25 | 87 项 |
| Paper 26.3 | 25 | 87 项 |
| Lophine 26.3 | 25 | 87 项 |

新增连接兼容检查覆盖新旧事件、代理转发地址、多个并发连接、拒绝登录的关闭事件、没有关闭事件时的连接清理，以及离线背包恢复的登录保护。管道交互实体尺寸与显示元数据使用实际服务端原生索引核对；实体移动包按运行协议测试，旧协议也验证出界移动过滤与重新进入范围后的同步。

所有旧版本使用独立世界。此次回归主要使用模拟玩家，包含区域线程上的真实碰撞与原生假体检查；没有在每个版本分别人工验证多人画面、跨版本客户端或所有可选联动。Spigot 与 1.21.4 不在本次支持范围。

## 之前的验证概况

2026-12-09发布目录完整构建成功，并在Paper与Lophine/Folia上各通过86项回归。覆盖上传下载GUI的红绿进度、关闭中断、阶段保留、重复关闭隔离、手动死者任务及扫描兼容，也包含击杀、会议、俯视、管道、颜色标识和背包恢复等流程。

回归包含模拟玩家和调度器，不代表所有客户端画面或多人组合均已人工验证。以下为历史验收记录，保留当时的环境和范围；当前功能以[玩法详解](gameplay.md)和源码为准。


## Folia（Lophine 26.3）

- 启动日志：`调度器=Folia`、`地图=1`、`TrChat 联动已启用 ... channelsReady=true`、`聊天模式: TRCHAT`。
- 假人通过 Lophine Carpet `/player` 创建；4 人开局。
- **开局**：STARTING 冻结（跳跃力归零、移动速度保持 0.100，不再触发 FOV 放大）、ADVENTURE、入场点分配、10 秒后 PLAYING（speed=0.200、slot7=STONE_BUTTON、伪装者 slot8=BONE）；失明/黑暗按倒计时下发 200 tick（10 秒），假人客户端无法做视觉确认。
- **会议冻结**：存活玩家传送回入场点后 speed 仍为 0.200，移动速度属性未被归零，不会造成视角放大。
- **击杀/尸体**：击杀结果 true，尸体数 1，死者 SPECTATOR、背包清空；死者可自由移动并继续做死者任务；死亡位置留下玩家头颅尸体；活人 `canSee(死者)=false`，死者自己 true。
- **越界**：死者/活人传送到 `2000,100,2000` 后 1 秒内被拉回地图内/入场点。
- **任务**：3 crew × 3 任务 = 9 真任务；虚拟实体 24；密码/电线/按序三个 GUI 均通过模拟点击完成；长任务 A 点读条进入 2/2；测试地图 `dead-task.stand-seconds: 10` 已验证：死者传送到任务点后 6 秒仍未完成，12 秒后完成并计入 1/9；随后用 debug 完成任务至 9/9，触发 `任务胜利`、地图释放、实体清 0。
- **会议**：紧急会议 candidates=3，投票 2:1，放逐 Bot2（impostor），`aliveImpostors=0` → 普通人胜利，状态 WAITING。
- **清理**：对局结束玩家恢复 CREATIVE/原速度/空槽位/原位置，尸体/虚拟实体/BossBar/侧边栏清理。

## Paper 26.3-231（独立临时服）

- 启动：`调度器=Paper`、`地图=1`、`TrChat 联动已启用 ... channelsReady=true`、SQLite 就绪。
- `amongus debug status` / `list` / `settings example` 在 Paper 控制台正常执行。
- 未在 Paper 上进行完整多假人对局（Paper 无 Lophine `/player` 假人）。

## 4.7 六项验收

| # | 测试 | 结果 |
|---|---|---|
| 1 | 活人进死者频道 | `chanjoin Bot2 AmongUsDead=false`；`chatguard /channel join AmongUsDead` blocked=true |
| 2 | 死者切公共频道 | 死者 `chatguard /channel join Normal` blocked=true；AsyncChatEvent 死者分支强制死者投递 |
| 3 | 死者私聊活人 | `chatguard /msg Bot3 hi` blocked=true；`TrChatPrivateEvent` 同样取消 |
| 4 | 活人和死者消息互相隔离 | `CHAT_ROUTING_OK` 测试覆盖 TrChat 与内置模式。死者收不到活人的对局消息，活人也收不到死者的对局消息。 |
| 5 | 死者退出再进 | 踢出重进后 `chatinfo Bot1`：dead=true、offline=false、session=AmongUsDead、channelsReady=true、gameAtt/deadAtt=true |
| 6 | 强制重启 | 强杀 Java 后重启，`chatinfo Bot2`：inGame=false、session=Normal、gameAtt=false、deadAtt=false |

补充：
- 死者消息不经过 TrChat，misidechat 不会触发；控制台可看到投递 recipients 审计。
- 气泡屏蔽未做客户端截图验证；机制上死者消息未进入 TrChat，且未把 `AmongUsDead` 加入 misidechat 白名单。
