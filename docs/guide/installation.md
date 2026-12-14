# 安装与构建

[← 项目首页](../../README.md) · [文档导航](README.md)

## 环境

| 项目 | 版本 |
|---|---|
| 服务端 | Paper／Folia 分支；本轮验证版本见下表 |
| Java | 插件字节码目标 Java 21；服务端运行时要求见下表 |
| 编译基线 | Paper API 1.21.10-R0.1-SNAPSHOT |
| Gradle | 9.4.0（本机缓存） |
| PacketEvents | 2.14.0（`folia-supported: true`） |
| TrChat | 2.5.2（TabooLib 6.3 运行时模块） |
| misidechat | 1.2.1-folia-trchat-test |
| SQLite JDBC | 3.50.3.0（通过 `plugin.yml` 的 `libraries` 加载，不打包） |
| MySQL Connector/J | 26.10.0（可选 MySQL 8.4+ 后端，驱动由 `libraries` 加载） |

## 服务端兼容范围

同一个插件 JAR 用于以下已经实际启动并运行回归检查的环境：

| Minecraft | 实测服务端 | 本轮测试 Java |
|---|---|---|
| 1.21.10 | Leaves（Paper 分支） | 21 |
| 1.21.11 | Lophine（Folia 分支） | 21、25 |
| 26.1.2 | Lophine（Folia 分支） | 25 |
| 26.2 | Lophine（Folia 分支） | 25 |
| 26.3 | Paper、Lophine（Folia 分支） | 25 |

本轮最低支持版本为 **1.21.10**。未列出的版本、构建和联动组合尚未逐一验证；Spigot 和 1.21.4 暂不支持。1.21.4 缺少当前使用的原生玩家假体等 API，不能靠修改 `api-version` 运行。

Java 21 字节码可以在 Java 25 上运行，但服务端本身也有 Java 要求：本轮 26.x 使用 Java 25。升级 Java 不会补齐旧版服务端缺失的 API。更新前备份世界；验证旧版时使用独立世界，不要直接降级新版世界。

回归范围与局限见[测试与验收](testing.md)。上表不代表已经在所有版本分别人工验证 TrChat、MiSideChat 或 MySQL 联动。

## 从源码构建

构建使用 Java 25 工具链，通过 `--release 21` 生成 Java 21 字节码。仓库提供 Gradle Wrapper：

```sh
./gradlew build
```

Windows：

```powershell
.\gradlew.bat build
```

已安装匹配版本的Gradle时，也可执行 `gradle build`。产物位于 `build/libs/`，版本由 `gradle.properties` 决定；使用没有 `-plain` 后缀的JAR。

## 安装和更新

1. 安装PacketEvents，将AmongUs JAR放入服务端的 `plugins/`。
2. 启动一次生成 `plugins/amongus/config.yml` 和默认地图，按[地图制作](maps.md)填写自己的世界、区域和坐标。
3. 使用 `/amongus` 打开选图菜单，加入房间并设置玩法。
4. 更新Java代码或JAR时，完整停服、备份旧JAR后替换并重启。配置重载见[命令与权限](commands.md)。

TrChat和MiSideChat为可选联动，配置方法见[聊天与插件联动](chat.md)。

> 本插件使用legacy `plugin.yml`；PacketEvents通过插件共享类加载器访问，TrChat通过反射接入。
