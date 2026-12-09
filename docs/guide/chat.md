# 聊天与插件联动

[← 项目首页](../../README.md) · [文档导航](README.md)

## 采用的架构

默认 `chat.mode: AUTO`。TrChat 的频道、玩家状态和事件监听可用时，活人聊天可使用 TrChat 的频道和格式。未安装 TrChat、当前世界未启用 TrChat、接入出错或玩家尚未加入游戏频道时，插件用内置格式投递对局聊天。设置 `chat.mode: PLAIN` 可强制使用内置模式。

1. **死者发送者完全绕过 TrChat**
   - `AsyncChatEvent` `LOWEST` 取消死者消息；
   - 用本插件 MiniMessage 格式逐个发送给同一局死者（含自己）；
   - 因此消息不会进入 TrChat，misidechat 不会生成任何气泡。

2. **活人发送者保留 TrChat 格式**
   - 活人在 `AmongUsGame` 频道发言；
   - `TrChatReceiveEvent` 按收件人过滤。默认仅投递给同一局的存活玩家，`alive-scope-only` 控制 TrChat 投递是否限制在本局。
   - TrChat 联动中的活人与死者保持双向隔离。无 TrChat 时启用 `dead-can-see-alive-chat` 可让同局死者接收活人发言，默认开启。`alive-only-in-meeting` 控制活人是否只在会议发言。

3. **多层兜底**
   - `TrChatSendEvent`：对局内玩家在错误频道发言 → 取消；
   - `TrChatPrivateEvent` 拦截对局中的跨频道私聊；
   - `PlayerCommandPreprocessEvent`：拦截频道切换命令与死者私聊/广播命令；
   - 临时 `PermissionAttachment` 只用于频道 UX/TrChat 权限，不作为安全边界。

## 频道文件

插件会在 `plugins/TrChat/channels/` 自动创建：
- `AmongUsGame.yml`：`Join/Listen-Permission = amongus.channel.game`，`Always-Listen: true`，`Target: ALL`，`Proxy: false`
- `AmongUsDead.yml`：`Join/Listen-Permission = amongus.channel.dead`，`Always-Listen: true`

并通过 TrChat `ChannelManager.loadChannels(console)` 反射重载（不使用 `Bukkit.dispatchCommand`，避免 Folia onEnable 线程报 “Dispatching command async”）。

## misidechat

- misidechat 只对 `trchat.channels` 白名单内的频道生成漂浮文字。
- **不要**把 `AmongUsDead` 加入白名单。
- 如果希望活人对局聊天气泡，可加入 `AmongUsGame`（测试服已配置为 `[Normal, AmongUsGame]`）；死者消息永远不经过 TrChat，因此不会触发气泡。
- 插件启动会检查该白名单，若发现死者频道会告警（`chat.misidechat-guard`）。
- 配置修改后需要重启服务器（misidechat 在启动时读取该列表）。

## 清理

- 对局结束/退出/插件禁用：撤销临时权限、恢复原频道/默认频道、移除频道监听。
- 玩家进服若不在对局中但 TrChat 残留死者/对局频道：自动重置为默认频道并清理残留权限。
- 对局中重连会按当前存活状态恢复对局频道或死者频道，以及任务显示与权限。
