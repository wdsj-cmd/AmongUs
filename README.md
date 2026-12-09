# AmongUs

Minecraft中的类Among Us狼人杀玩法插件，支持Paper和Folia。玩家加入地图后随机分成普通人与伪装者，通过任务、破坏、击杀和会议投票决定胜负。

[下载Release](https://github.com/wdsj-cmd/AmongUs/releases) · [文档导航](docs/guide/README.md) · [更新记录](CHANGELOG.md)

## 怎么玩

1. 输入 `/amongus`（或 `/amg`、`/au`）打开选图菜单，选择地图排队。地图多时可以翻页。
2. 第一位加入者成为房主，可在开局前调整任务数、击杀冷却、会议、职业等偏好；人数达标后开始对局。
3. 普通人完成各处任务并寻找伪装者；伪装者混入人群，使用击杀、破坏和管道阻止普通人。
4. 发现尸体后报告，或在会议点发起主动会议。讨论后投票放逐嫌疑人，平票或跳过时可无人出局。
5. 普通人完成全部真任务或让所有伪装者出局即可获胜。伪装者人数达到存活普通人数，或限时破坏未被修复时，伪装者获胜。

## 主要玩法

- **任务**：包含电线、刷卡、导航、供油、扫描、清理管道等，多段任务需要按顺序完成。上传/下载使用红绿玻璃进度界面，关闭会中断当前阶段。
- **击杀与识别**：范围内瞄准谁就优先选择谁；没有瞄准有效目标时选择最近玩家。名字、Tab、尸体和投票界面带帽子颜色，方便认人。
- **会议**：报告尸体或主动开会后进行讨论与投票；主动会议次数、投票信息等可按房间设置调整。
- **破坏与管道**：伪装者可破坏灯光、通讯、反应堆、氧气和门，并通过相连管道移动；普通人需要前往终端修复。
- **监控与俯视**：地图配置后可查看监控或使用空地图俯视，显示个人位置和房间名；会议中可回忆开会前的位置。查看时留在原地的假体仍可被击杀，管道俯视除外。
- **死者与聊天**：死亡后旁观，可按房间设置继续任务。活人和死者使用不同聊天范围，可选联动TrChat和MiSideChat。
- **职业与偏好**：支持大嗓门等职业，可设置分配人数和概率；房主偏好会保存，方便下次使用。

详细规则和操作见[玩法详解](docs/guide/gameplay.md)。

## 按需求阅读

| 你的需求 | 文档 |
|---|---|
| 我是玩家，想了解任务、会议和各项操作 | [玩法详解](docs/guide/gameplay.md) |
| 我是服主，准备安装或升级 | [安装与构建](docs/guide/installation.md) |
| 我要改冷却、人数、音效、消息等设置 | [全局配置](docs/guide/configuration.md) |
| 我要做地图、连接长任务、设置管道和俯视点 | [地图制作与配置](docs/guide/maps.md) |
| 我要查命令和权限 | [命令与权限](docs/guide/commands.md) |
| 我要接数据库或了解背包恢复 | [数据库与状态恢复](docs/guide/database.md) |
| 我要配置活人/死者聊天与气泡 | [聊天与插件联动](docs/guide/chat.md) |
| 我是开发者，要添加任务或职业 | [开发与扩展](docs/guide/development.md) |
| 我要排查问题或了解验证范围 | [排错与限制](docs/guide/troubleshooting.md) · [测试记录](docs/guide/testing.md) |

配置示例：[全局配置](src/main/resources/config.yml) · [默认地图](src/main/resources/maps/example.yml) · [分组任务地图](src/main/resources/maps/test2.yml) · [测试地图](examples/test.yml)。

## 致谢

选图菜单、排队表现和部分实现参考MeowsHideAndSeek，感谢作者[WindsorMacmillan](https://github.com/WindsorMacmillan)。
