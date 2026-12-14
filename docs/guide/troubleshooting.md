# 排错与限制

[← 项目首页](../../README.md) · [文档导航](README.md)

### 旧版服务端插件红名

- `Unsupported API version 26.3`：加载的是旧版插件 JAR，其 API 声明高于服务端版本。替换为兼容构建并完整重启；仅升级 Java 无法解决。
- `UnsupportedClassVersionError`：插件或依赖的字节码高于当前 Java。当前兼容构建目标为 Java 21；26.x 服务端仍需 Java 25。
- `NoSuchMethodError`／`NoClassDefFoundError`：核对[实测版本表](installation.md#服务端兼容范围)，不要只改 `plugin.yml` 伪装成低版本兼容。提交问题时附启动日志、服务端版本、Java 版本与 PacketEvents 版本。

### 其他限制

1. **Lophine 控制台插件命令 bug**：从控制台直接执行本插件命令会触发 `CommandSourceStack.getLevel() == null` 的 NPE（Lophine 平台问题）。请使用：
   `execute in minecraft:overworld run amongus ...`
   或将命令交给玩家执行。Paper 无此问题。
2. **离线模式皮肤**：测试服 `online-mode=false`，尸体头颅皮肤取决于服务端玩家档案；离线模式需要按服务端实际情况处理皮肤档案。
3. **旁观模式 GUI**：自动死者任务使用读秒；关闭自动任务后，插件临时切冒险模式打开GUI，关闭后恢复旁观。原始旁观模式的交互限制通过该流程处理。
4. **崩溃恢复**：背包与状态保存在数据库快照中；离线写入、恢复标记和登录兜底见[数据库与状态恢复](database.md)。
5. **气泡**：本测试服已把 `AmongUsGame` 加入 misidechat 白名单（`[Normal, AmongUsGame]`），活人对局聊天气泡已启用；迁移到新服务器时需在 misidechat 配置中同步添加并重启。死者气泡已从机制上屏蔽。
6. **代码更新需要停服重启**：不要用PlugManX等工具热重载JAR，旧类加载器失效会导致NoClassDefFoundError。配置或地图可按[命令文档](commands.md)使用插件自己的reload。
