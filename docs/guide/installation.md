# 安装与构建

[← 项目首页](../../README.md) · [文档导航](README.md)

## 环境

| 项目 | 版本 |
|---|---|
| 服务端 | Lophine 26.3（Folia），MC 26.3 |
| Java | Temurin 25.0.5 |
| Paper API | 26.3.build.262-stable |
| Gradle | 9.4.0（本机缓存） |
| PacketEvents | 2.14.0（`folia-supported: true`） |
| TrChat | 2.5.2（TabooLib 6.3 运行时模块） |
| misidechat | 1.2.1-folia-trchat-test |
| SQLite JDBC | 3.50.3.0（通过 `plugin.yml` 的 `libraries` 加载，不打包） |
| MySQL Connector/J | 26.10.0（可选 MySQL 8.4+ 后端，驱动由 `libraries` 加载） |

## 从源码构建

需要Java 25。仓库提供Gradle Wrapper：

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
