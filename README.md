# AmongUs（Minecraft 26.3 / Folia / Paper）

类 Among Us 的狼人杀玩法插件。已在 **Lophine 26.3（Folia 分支）** 上完成构建与对局验证，并在一份独立的 **Paper 26.3-231** 测试服上验证了启动、调度器选择、地图加载与 TrChat 频道联动。

- 源码包名：`top.arcmc.amongus`
- 下载：[GitHub Releases](https://github.com/wdsj-cmd/AmongUs/releases)
- 更新：[2026-12-09 更新说明](docs/updates/2026-12-09.md) · [更新记录](CHANGELOG.md)
- 示例地图：[`examples/test.yml`](examples/test.yml) · [`src/main/resources/maps/test2.yml`](src/main/resources/maps/test2.yml)

---

## 1. 环境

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

### 构建

```powershell
# 项目已配置 Java 25 toolchain、Shadow、UTF-8 编码
gradle build
# 或使用本机缓存的 Gradle：
& "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.4.0-bin\lcvyxq3t37f6mx9miaydrrgs\gradle-9.4.0\bin\gradle.bat" build
```

产物：`build/libs/amongus-1.0.3-SNAPSHOT.jar`。复制到服务器的 `plugins/` 目录后重启。

> 本插件是 legacy `plugin.yml` 插件；PacketEvents 通过 legacy 插件共享类加载器访问，TrChat 全部通过反射访问（不依赖 TabooLib 编译期类）。

---

## 2. 功能

### 2.1 房间与排队
- `/amongus` 或者/amg 打开 54 格选图箱子菜单（白玻璃背景、地图图标、人数叠加、房主/排队/游戏中状态）。
- 有玩家加入排队时，聊天栏通知该图已在排队的其他玩家：“{玩家} 加入了 {地图} 的排队（当前 N 人）”；加入者本人收到确认提示，并收到当前房间设置摘要（速度/击杀/会议/任务数/进度条/死者任务/任务可视化）。
- 排队期间显示黄色 BossBar：地图名 + 当前人数 + 等待倒计时（默认 10 分钟）；不显示玩家名字。人数未达最低要求时显示 `当前人数/最低人数`，达到后开始倒计时；归零时默认自动开局，也可由房主提前开始。
- 倒计时通过 `waiting-countdown-seconds` 配置，`waiting-auto-start` 控制归零是否自动开局；`waiting-auto-start: false` 时归零显示“等待房主开始”。
- 菜单悬停已排队/对局中的地图时显示当前玩家名字：房主单独一行，其余玩家按 MeowsHideAndSeek 风格每 40 字符折行显示为灰色名字。
- 地图占用锁：对局开始后地图显示“游戏中”，其他玩家不能排队；清理完成后释放。
- 开局异常自动回滚：`startMatch` 内部异常会恢复参与者状态并把地图放回 `WAITING`，不会卡在 `STARTING` 导致“没人被传送但地图显示进行中”。
- 无人对局检测：`STARTING / PLAYING / MEETING` 下连续 5 秒没有任何在线参与者时，自动释放地图状态并记录警告。
- 第一个排队者成为房主；房主离开自动顺延。
- `/amongus votehost <玩家>` 发起换房主投票，默认过半数通过；`/amongus vote yes|no` 投票。
- 房主开始：人数达标后点击菜单“立即开始”；最低人数取 `config.min-players` 与地图 `min-players` 的较大值。
- debug 强制开始忽略人数限制；任务点不足时自动降低本局任务数并警告。

### 2.2 房间设置（仅房主、仅排队）
- 奔跑速度、击杀范围、击杀冷却、会议时长、会议启动冷却、伪装者人数上限（1~4）、公共/短/长任务数（公共任务不足会阻止开局。短、长任务优先分配未使用的点，分完后在玩家之间均衡复用，每名玩家的任务点各不相同）、进度条模式、死者是否可做任务、死者任务方式（自动读秒 / 手动 GUI）、任务可视化（做任务时玩家周身粒子）、职业设置子菜单、恢复默认。
- 房主设置按 UUID 存入数据库的 `player_settings` 表。房主变更时应用新房主的偏好，对局开始后锁定本局设置。
- 偏好通过 `AsyncPlayerPreLoginEvent` 异步预加载到内存缓存；修改后 1 秒合并写库；缺失/非法字段逐项回退 config 默认值。
- 房主每次真正修改设置时，向房间内所有排队玩家广播“谁调整了哪项设置、改成了什么”；点击“恢复默认”也会广播。

### 2.3 开局
- 随机分配入场点（不重复），记录每人的入场点用于会议传送。
- 10 秒过场：PacketEvents 客户端失明/黑暗（时长与倒计时一致，均为 10 秒）+ 冻结（跳跃力 0、gravity=false、velocity=0、PlayerMoveEvent 位置回拉、周期守卫）。
- 失明/黑暗会同时写入真实药水状态（结束时清除），并在传送完成后及 20 tick 后再次补发，避免跨世界传送导致个别玩家客户端 respawn 后丢失效果。
- 冻结不修改 `MOVEMENT_SPEED`，避免原版客户端因移动速度属性归零而放大 FOV；会议冻结同样不改变视角缩放。
- 房间奔跑速度会同时设置 `MOVEMENT_SPEED` 与内部 `walkingSpeed`，使原版 FOV 计算比值为 1；提高速度不会再把开了广角的玩家变成超广角。
- 伪装者快捷栏第 1 格放击杀骨头，第 2 格放会议按钮，第 3 格放破坏菜单。普通人的会议按钮在第 8 格。对局物品禁止丢弃、移动或放置。
- 身份私聊告知；伪装者互相知道队友。
- 开局冻结结束后进入 `PLAYING`，启动击杀冷却与会议启动冷却。

### 2.4 击杀 / 幽灵
- 颜色辨认：Tab 玩家名后显示帽子颜色（存活和死者都保留）；与头顶名字、投票颜色一致。快捷栏第 4 格发放命名染料“我的颜色：红色”等，受对局物品保护。原版仅有 16 种染料，栗色、浅粉等扩展帽色使用相近染料，名称仍标明准确颜色。退出或结束对局恢复原有 Tab 名称/前缀。
- 每名伪装者独立记录击杀冷却。成功击杀只重置本人冷却和本人目标轮廓，不影响队友；开局及会议结束统一重置各人的冷却。空刀、目标失效或距离/视线校验失败不消耗冷却，断线重连保留本局个人剩余冷却。 存活伪装者的计分板显示本人剩余秒数，归零显示“击杀：已就绪”，并只向本人发送一次聊天提醒；会议、死亡及对局结束期间不提醒。提示文字可在 `messages.kill.sidebar-cooldown`、`sidebar-ready`、`ready` 中调整；关闭计分板仍会收到到期提醒。
- 伪装者人数按 `min(伪装者人数上限, max(1, floor(开局人数 / 4)))` 分配，房间中的“伪装者人数上限”可调 1～4，默认仍为 1。上限设为 4 时，12～15 人分配 3 名，16 人及以上最多分配 4 名；单人调试为 0 名。地图仍需提供足够的 `max-players` 和入场点才能容纳 16 人。
- 伪装者手持击杀骨头时，其他玩家看到的是空手。冷却结束后，伪装者本人会看到范围内最近可击杀目标的轮廓，监控台假体也可成为目标。右键或左键挥臂触发击杀，左右键间隔 120ms 去重。
- 死者：切旁观、对活人不可见（`hidePlayer` + `DestroyEntities` 发包）、发包玩家头颅尸体（虚拟 `ITEM_DISPLAY` + 交互实体）、进入死者频道。
- **个人世界边界**：只给对局内玩家发送 `WrapperPlayServerWorldBorder`（中心/大小基于地图 region）；对局外玩家视角不受影响。边界外由服务端守卫强制 `teleportAsync` 拉回。
- 幽灵越界保护：每 10 tick 检查，死者默认开启；存活玩家可配置（默认开启）。回到最后合法位置，兜底为入场点。
- 击杀选人：距离与视线合格的普通人中，准星实际指向的玩家优先（多人重叠取射线先碰到的身体）；没有瞄准任何有效目标则取最近玩家。轮廓预览与击杀共用选人规则，仍在提交击杀时复查距离/隔墙和本人冷却。尸体头颅上方显示死者名字及 `[颜色]`，文字有墙体遮挡，报告或清理时一并移除。
- 名字隔墙隐藏：对局开始时把参与者加入 `amongus_nametags` 队伍，隐藏能透墙的原版名字牌，再用虚拟 `TextDisplay` 显示玩家名。关闭文字的 `SEE_THROUGH` 标记，名字会被墙体遮挡；每 2 tick 跟随玩家更新，只向同局中实际跟踪且能看见该玩家的查看者发送。遵守地图视距（伪装者为 n+4）、死亡、管道与监控隐藏；关灯时普通人只能看见 4 格内的名字。会议期间跟随会议的玩家可见规则，对局结束移除虚拟名字并恢复原版名字牌。
- 信息防泄露：对局世界的原版 `LOCATOR_BAR` 玩家定位条会关闭并在结束后恢复；对局中拦截 xaero/journeymap/voxelmap/minimap/radar/bluemap 等自定义通道，拒绝向小地图类模组提供位置数据。
- 视距内实体恢复使用固定跟踪快照，每次刷新最多重配对 2 个实体，未成功收到生成包的目标至少间隔 1 秒重试；避免隐藏/显示回调反复改动遍历列表造成区域线程卡顿。限额不影响继续剔除视距外玩家，也不会强行显示被其他插件隐藏的玩家。
- Folia 的原版名字隐藏只通过客户端队伍包完成，不调用它不支持的 Bukkit 记分板修改 API；隐藏、刷新、离局和停服恢复均走发包路径。其他插件发来的队伍创建或更新仍会被拦截，保留前后缀等属性并强制隐藏原版名字。
- 同皮肤识别：每名玩家会获得一个唯一颜色的染色皮革头盔（20 色循环分配，颜色随玩家状态保存），头盔带绑定诅咒且标记为对局物品，不能自行取下或移动；对局结束由背包快照恢复原装备。
- 对局名字下方另显示一行 `[颜色名]`，例如 `[红色]`，文字使用对应帽子的实际 RGB。支持全部 20 种系统颜色，随玩家状态保留；两行共用原有的隔墙遮挡和玩家可见规则。
- 角色顺序与帽子颜色独立随机，伪装者不会固定占用红、蓝等前几个颜色；20 人以内颜色互不重复，超过 20 人沿用调色板循环复用。
- 投票界面的玩家头颅在名字下方显示同样的 `[颜色名]`。投票聊天提示也会标注投票者的帽子颜色；开启公开投票时同时标注目标，例如 `玩家A[红色] 投给了 玩家B[蓝色]（1/5）`，匿名投票继续隐藏目标与跳过选择。
- **TAB 兼容**：TAB 的 `scoreboard-teams` 模块会把自己的队伍 `NAME_TAG_VISIBILITY` 重设为可见，覆盖本插件的隐藏。插件现在同时在自己的 PacketEvents 出站监听里把所有发给对局玩家的队伍包强制改成 `NEVER`，并缓存原始队伍信息在开始/结束时补发；使用 TAB 时仍建议在 `plugins/TAB/config.yml` 设置 `scoreboard-teams.enabled: false`，然后 `/tab reload` 或重启。
- 对局内存活玩家的可见距离可在每张地图的 YAML 中通过 `vision-distance` 设置，允许 0 到 128 格，0 表示不限制。省略时继承 `config.yml`，默认 16 格。超过距离的玩家实体会隐藏。
- Xaero 小地图：`config.yml` 的 `xaero-mode` 支持 `OFF / FAIR_PLAY / FULL_DISABLE`。服务器通过隐藏颜色的系统聊天消息强制 Xaero 客户端进入公平模式（`FAIR_PLAY` 关闭实体雷达/洞穴模式，`FULL_DISABLE` 隐藏小地图），无需玩家手动设置；仅对遵守该协议的 Xaero 客户端有效，其他小地图模组需客户端自行关闭。
- 监控台在地图 `cameras.console` 配置，存活玩家靠近后右键进入。摄像头由 `cameras.points` 定义并按配置顺序循环，`location: [x, y, z, yaw, pitch]` 指镜头位置和朝向。末影之眼可用 `model-location: [x, y, z]` 单独放置。
- 监控台的望远镜带绿色高亮。摄像头被观看时发红光，当前镜头对它的观看者隐藏。选中快捷栏物品后右键使用。第 1 格铁门退出，第 2、3 格显示可用的切换按钮。只有两个镜头时保留一个切换按钮，退出后恢复原来的快捷栏。玩家在监控台留下可被击杀的人偶，死亡时尸体留在台旁。通信故障或会议开始会结束监控。
- 俯视地图：配置 `map-view` 后，所有存活玩家快捷栏第 5 格会得到空地图，右键使用。普通模式复用监控的前三格退出/切换操作，原地留可被击杀的假体；监控与地图的假体上方都显示本人名字和帽子颜色，文字遵守可见距离、关灯及墙体遮挡。退出、会议、断线和被杀均清理视角与假体。
- 地图/监控假体：跳跃或下落时打开会把假体脚部对齐脚下4格内最近的碰撞面，半砖、台阶保留实际高度；名字、击杀判定与退出位置使用同一坐标。附近没有落脚点时需落稳后再打开，提示可在 `messages.camera.ground-required` 修改。管道地图不生成假体，会议地图仍返回原会议座位。
- 会议中倒计时独占ActionBar；地图的打开、切换、定时操作提示及退出清屏都不会覆盖倒计时。会议外继续显示地图/监控提示，按钮物品说明不受影响。
- 开图音效单独配置在全局 `config.yml` 的 `map-open-sound`：`id: minecraft:item.book.page_turn`、`volume: 1.0`。支持原版/资源包音效；音量0关闭，`/amongus reload config`后下一次打开生效。普通/管道/会议地图成功打开时只向本人播放一次，切换镜头、关闭、拒绝或传送失败不播放，监控继续独立处理。
- 管道对齐：`vents.offset`及单入口`offset`的X/Z同时用于门板和人物位置，人物脚部Y仍取`location`中的Y；offset.Y只调整门板/点击判定高度，避免把人物埋进地板。进入、切换、俯视位置柱、关图返回、会议前位置回忆使用相同的人物坐标。未配置offset的旧地图保留原坐标。
- 地图自由视角：普通、管道和会议俯视都可自由转头；地图点位配置的 yaw/pitch 只决定进入或切换时的初始角度，监控镜头仍固定朝向。位置标记使用加粗的全亮发光柱、底部金色十字和放大文字（你的位置 / 会前位置 / 当前管道），只发给本人；文字可在 `messages.map-view.marker-self`、`marker-meeting`、`marker-vent` 自定义。
- 位置光柱：普通状态打开地图也会持续显示仅本人可见的信标样式光柱，标记原地身体；切换镜头不改变标记位置。会议期间存活玩家可关闭投票界面后打开地图，光柱显示本次会议开始前的身体/当前管道位置，而不是会议座位或空中镜头。退出地图回到会议座位并继续冻结，再用石头按钮打开投票；会后先关闭地图并返回座位再解除冻结。
- 管道俯视：管道内第 4 格保留空地图，打开后使用 `map-view.vent-point` 固定镜头，无地面假体；前三格管道移动/离开按钮保持不变。切换管道只改变当前出口和仅本人可见的信标样式光柱，镜头不移动；地图右键采用 250ms 去重，避免对墙点击产生的方块/空气双事件立刻关闭视角；再次右键空地图返回当前出口并留在管道，右键铁门则从当前出口离开。传送尚未完成时不接受再次切换。通讯故障同监控一样结束俯视。
- 伪装者管道使用 `vents.points` 配置入口坐标和 `links` 相连关系，连接会自动双向补全。存活伪装者右键高亮的入口进入后原地冻结、对其他人隐身，并看到相连管道的高亮。快捷栏从左到右显示退出铁门和可用的切换物品。弩和箭按方向切换，名称显示目标管道。只有一个目的地时只显示箭。进入和离开时播放短暂传送门粒子。主动或强制退出都会恢复原来的快捷栏物品及选中槽。
- 中途退出后，插件等待 `config.yml` 的 `disconnect-grace-seconds`（默认 30 秒）。宽限内重连的存活玩家恢复对局物品、身份和可见性，已死亡的玩家继续旁观。宽限结束仍未回来时，移除该玩家的任务并重新检查剩余人数和胜负。
- 胜负：所有伪装者出局 → 普通人；伪装者数 ≥ 存活普通人数 → 伪装者；所有真任务完成 → 普通人。

### 2.5 会议
- 报告尸体（右键尸体交互实体）或会议区域内右键石头按钮（需度过启动冷却）。
- 伪装者手持击杀骨头时不会报告尸体，避免挥刀后立刻误触报告；需要报告时先切换到空手或其他物品，再右键尸体。持骨头瞄准尸体时会提示切换物品，每秒最多提示一次，文字可通过 `messages.meeting.report-holding-bone` 自定义。
- 报告尸体时聊天栏广播“{玩家} 报告了 {死者} 的尸体！”，同时把死者名字写入会议日志。
- 会议开始前会扫描场上仍存在的尸体并在聊天栏公布**死者名字**（不公布尸体位置）：主动（紧急）会议公布全部未报告死者；报告尸体开会时除了“{玩家} 报告了 {死者} 的尸体！”外，还会公布其他未报告死者。随后尸体统一清理。
- 会议开始会在聊天栏提示存活玩家：右键背包中的石头按钮可重新打开投票界面。
- 会议开始或在会议中重连时，统一切到第 4 格空手槽，避免伪装者手持击杀骨头。
- 存活玩家传送回各自入场点并冻结；死者不传送、继续旁观。冻结使用位置回拉，不归零移动速度，因此会议中不会出现 FOV 放大。
- 箱子投票 GUI：玩家头颅、跳过、关闭；票数最多者被放逐，平票/跳过最多/无人投票 → 无人出局。
- 投票期间不显示任何候选人的实时票数；投票后立即锁定并关闭投票 GUI，本次会议不能改票；会议结束后按现有公布流程统一广播每位候选人的得票、跳过票和放逐结果。
- 每次投票结算都会公布剩余伪装者数量。有人被放逐时，按放逐后的存活人数计算。
- 所有存活选民完成投票后立即结算，不再等待剩余会议倒计时；有人中途退出时按剩余选民判断。
- 放逐者变旁观者并进入死者频道；会后重置击杀/会议冷却、解除冻结、恢复任务高亮/指引。
- 投票结果、放逐身份、胜负均写入控制台审计日志。
- 对局记录、玩家记录和赛前背包快照写入所选数据库。对局结算时恢复在线玩家的背包，也会尝试写回离线玩家的存档。未完成的恢复记录会保留，供重试或玩家下次登录时核对。

### 2.6 任务
- 16 种任务：
  - 箱子 GUI：密码键盘 `password`、连接电线 `wires`、按序点击 1~9 `sequence`、刷卡验证 `swipe`（命名牌指针以随机速度移动，每次回弹换速度，进绿区时点击）、解锁舱门 `manifold`（1~10 按序）、护盾系统 `shields`（翻转自身+相邻节点全部点亮）、检验样本 `sample`（开始检验后可关闭 GUI 离开，倒计时保存在 TaskManager 并显示在侧边栏，完成后回到任务点找异常样本）、配电 `divert`（两步长任务）、击落陨石 `asteroid`（石头每 3 秒随机换位，点击 10 次完成，每次点击在配置的 explosion 坐标轮流播放爆炸特效；爆炸属于“任务可视化”，关闭后不播放）。
  - 航向校准 `heading` 用箭头调整偏航角和俯仰角。航线规划 `course` 只允许移动到相邻安全格。
  - 垃圾处理 `waste` 先把废料分类并封箱，再去排放口泄压出舱。引擎补给 `refuel` 先在仓库调压封罐，再到引擎端输送燃料。用 `next-point` 连接两处终端。
  - 下载并上传数据 `data_transfer`：两步长任务，分别打开下载、上传进度 GUI；中央21格由红玻璃板逐步变成绿玻璃板，显示百分比与剩余秒数。关闭界面或离开任务点取消当前阶段，重开从本阶段0%开始，已完成的上一步保留。扫描 `scan` 保持站桩读条。
  - 清理管道 `clean_vent`：靠近分配到的管道口打开界面，取走五件随机摆放的杂物即可完成。地图可把此短任务设在管道的入口坐标上。
- 定时类 GUI（`swipe` / `sample`）关闭界面或会议开始时自动取消计时任务。
- **任务进度**：每局按房间设置分配一次任务。已完成的任务会带着 ✔ 在列表里保留 10 秒，之后隐藏。BossBar 和任务胜利判定继续按原分配清单统计，玩家退出宽限超时等对局规则仍会调整计数。
- **长任务多段链**：`next-point` 可以连续指向多个点（A→B→C…，最多 16 段），每段独立 `area`/`display-name`/`wait-seconds`；链中间的节点不会再作为独立长任务起点。所有任务类型（GUI 任务与站桩读条）完成当前阶段时都会走步骤推进，最后一段才判定任务完成。
- 房间设置「任务可视化」开启时，扫描（`scan`）读条期间会在玩家头顶显示光环，光点沿身体向下落。`shields` 完成时在玩家周围生成向外飞散的光圈和火花。`asteroid` 每次点击陨石时在配置的 `explosions` 坐标播放爆炸粒子与音效。垃圾排放会从终端喷出云雾和碎屑，交付引擎燃料会喷出火花和烟。关闭「任务可视化」后，这些效果停止发送。
- 扫描读条期间仅扫描者听到信标环境音，完成或中断时停止。
- 读条时长：任务点 `wait-seconds` 优先；扫描用地图 `tasks.scan-seconds`，检验样本用 `tasks.sample-seconds`，数据传输用 `tasks.data-transfer-seconds`；地图未配置时回退全局 `config.yml`。
- 下载/上传 GUI 倒计时时间可在 map 文件中配置：地图级 `tasks.data-transfer-seconds`，或任务点 `wait-seconds` / `download-seconds` 单独覆盖。
- 公共任务全员相同；短/长任务按房间设置随机。
- **伪装者假任务**：按房间任务数生成同样的假任务列表，侧边栏显示“假任务：N”并逐条列出 `（假）`；任务点只发送发光显示实体（仅伪装者可见），**不注册 Interaction、不打开 GUI、不参与任务进度**，右键/左键击杀不会被任务点拦截。`/amongus tasks` 也会列出假任务。
- **Tab 列表防泄露**：死亡玩家和进入管道的伪装者使用实体隐藏 + 单独补发 `PlayerInfo` tab 条目，名字不会从 tab 消失，无法通过 tab 判断谁死亡/谁在管道。
- 每人独立发包侧边栏：身份、任务进度、每个任务的 `[区域] 名称` 和步骤。
- 任务点：每玩家独立虚拟 `ITEM_DISPLAY`（发光可穿墙）+ `INTERACTION` 右键判定；只发给拥有该任务的普通人；完成后移除。
- `highlight.mode`：`GLOW / PARTICLE / BOTH / NONE`；`highlight.distance` 控制 ActionBar 指引显示距离；可选 END_ROD 粒子光柱。
- 公开任务特效每局随机分配，最多覆盖船员人数的三分之一（向下取整，至少一名），每人最多一项，每个任务点最多分配一次公开特效。公共任务的特效只对本人显示。其余任务优先选普通点，数量不足时可以分配可视化类型，特效仍只对本人显示。
- 全局 BossBar：`ALWAYS / MEETING / NEVER` 三种模式。
- 会议开始关闭任务 GUI、暂停高亮/指引；会议结束恢复。
- 死者任务：死亡后固定旁观。房间设置“死者做任务”关闭时不能做；开启后由“死者任务方式”决定：
  - 自动读秒（`dead-task-auto: true`，默认）：靠近任务点后站立读条，每 10 tick 巡检推进；右键同一任务沿用当前进度，重复点击不重置或另开读秒。读条秒数支持地图级 `dead-task.stand-seconds` 覆盖。
  - 手动 GUI（`dead-task-auto: false`）：右键任务点后临时切冒险模式打开任务 GUI；关闭界面、完成任务或阶段推进会立即恢复旁观模式；站桩类任务仍使用读条，靠近任务点不会自动启动读秒。
- 同点任务占用按玩家独立：一条任务链开始推进后，必须先完成整条链，才能开始另一条共用坐标的任务。例如配电室→上引擎完成后，才可回配电室做下一条配电任务；不同任务 ID 但相同坐标也受限制。整链检查共用终点，避免两条任务进行到一半互相锁住。供油等同一条链内部返回同一位置仍正常，死者自动读秒也遵守该规则。
- 所有真任务完成 → 普通人胜利。

### 2.7 聊天 / 死者频道（TrChat + misidechat）
详见第 6 节。核心：
- 死者消息在 `AsyncChatEvent` LOWEST 直接取消并自行投递，**不进入 TrChat**，因此 misidechat 不会生成气泡。
- 活人消息走 TrChat 对局频道，逐收件人 `TrChatReceiveEvent` 过滤。
- 临时 `PermissionAttachment` 授予频道节点；命令、`TrChatSendEvent`、`TrChatPrivateEvent` 多层兜底。
- 无 TrChat 时，活人消息使用内置格式及本局接收名单。MiSideChat 可为名单中的附近玩家显示活人气泡。同局死者默认能接收活人发言，可用 `chat.dead-can-see-alive-chat` 调整。
- 重连时按当前存活状态恢复对局频道或死者频道。重启后进服自动重置残留频道。

---

### 2.8 破坏与修复

- 存活伪装者用快捷栏第 3 格的红石块右键打开破坏菜单，打开时切回第 4 格空手槽。其他玩家的客户端会隐藏这块红石。菜单仅显示当前地图设置的设施和门。
- 灯光、反应堆、氧气和通信破坏成功启动时，会向当前对局玩家播放一次提示音。地图的 `sabotage.emergency-sound` 可设置音效 `id` 和 `volume`，默认是 `minecraft:entity.ender_dragon.growl`、音量 0.85。音量设为 0 可静音。自定义 ID 由玩家加载的资源包提供。
- 正式开局和设施修复后，灯光、反应堆、氧气、通信共用地图的 `sabotage.facility-cooldown-seconds`，默认 30 秒，设为 0 可关闭。尸体报告提前解除反应堆或氧气故障时也开始冷却。破坏菜单显示剩余时间。关门开局即可使用，任一门组封锁时则需等所有门开启才能启动设施破坏。
- 每条 `sabotage.doors` 记录对应一个开关。用 `pos1/pos2` 指定第一扇门的两个对角，再用 `pos3/pos4`、`pos5/pos6` 等添加其他门。组内共用材质、封锁时长和 `cooldown-seconds`，所有门区合计最多 128 格。门开启后开始冷却，默认 15 秒，设为 0 可立即再次关门。反应堆、氧气和通信故障期间暂停新的关门操作。封锁用客户端方块包显示，存活玩家不能穿过，幽灵可以通过。
- 灯光故障会让存活船员获得黑暗和失明。右键电力室标记后，在箱子界面开启全部五个公用开关。通信故障会暂停普通任务的定位指引。右键通信终端，根据偏高或偏低提示调整三段信号，全部校准后点击同步。
- 反应堆由两名不同的存活玩家分别操作两个终端。先按下的人要保持界面开启，关闭界面、离开终端、死亡或掉线都会释放按钮。两侧同时按住就完成修复。
- 氧气有两个独立的四位密码终端。每个界面显示该站的密码，输对后该站保持通过，两站都通过才恢复供氧。反应堆或氧气倒计时归零时，伪装者直接获胜。
- 同一时间最多一项设施故障，关门可并行。优先用设施警告替换侧边栏的首个任务，只有关门时显示封锁提示。设施故障会阻止主动会议，尸体报告照常可用。尸体报告在倒计时归零前开启会议时，会解除关门、反应堆和氧气故障，并清空反应堆按钮与供氧终端进度。灯光和通信故障会保留。
- 在地图 YAML 的 `sabotage` 区段设置门区域、终端和倒计时。终端使用整数 `[x, y, z]`，设置在地面上方，故障期间会显示可右键的标记，也可右键该处或正下方已有的方块。参考 [测试地图](examples/test.yml) 和 [随包示例地图](src/main/resources/maps/example.yml)。

## 3. 命令与权限

### 玩家命令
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

### 热重载
- `/amongus reload`（权限 `amongus.admin`）：重载 `config.yml`、其中的 `messages` 以及 `maps/*.yml`，重建房间并**保留等待阶段的排队玩家、房主与房间设置**。
- `/amongus reload config`：只刷新配置与消息，对局进行中也可用。
- `/amongus reload maps`：只重载地图（对局进行中会被拒绝）。
- 对局进行中执行 `/amongus reload` 时只刷新配置与消息，地图部分会跳过并提示。
- 修改 Java 代码后仍需完整重启（或用 PlugManX 热重载，见文末注意事项）。

### 主要 debug 子命令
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

### 权限
| 节点 | 默认 | 说明 |
|---|---|---|
| `amongus.play` | true | 参与玩法 |
| `amongus.admin` | op | 管理 |
| `amongus.debug` | op | 调试（继承 admin） |
| `amongus.channel.game` | false | **仅插件临时授予** |
| `amongus.channel.dead` | false | **仅插件临时授予** |

> 不要把两个频道权限通过权限组/LuckPerms 静态授予；频道权限只是辅助，安全边界在插件投递层。

---

## 4. 配置

### 4.1 目录
```text
plugins/amongus/
├─ config.yml            # 全局配置 + 文本；不包含地图
├─ amongus.db            # SQLite（自动创建）
└─ maps/
   ├─ example.yml        # 首次启动自动生成
   └─ test.yml           # 测试服地图
```

### 4.2 config.yml 主要节点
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
- `database` 选择 SQLite 或 MySQL，配置见下文。
- `defaults.room`: 房间默认设置与“恢复默认”值
- `messages`: 全部可编辑文本（MiniMessage），包括 `task.*` / `meeting.*` / `chat.*`

#### 数据库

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

### 4.3 地图配置（`maps/<ID>.yml`）
一张地图一个文件，文件名即地图 ID。选图菜单按各地图的 `index` 从小到大排序，值相同时按地图 ID 排序。每页显示 45 张已启用且成功加载的地图，排在第 46 张的地图会自动出现在第二页。底栏箭头用于翻页。

例如，前 45 张地图的 `index` 是 `0` 到 `44`，给新地图的 YAML 写上 `index: 45`，它就会出现在第二页第一格。`index` 表示排序，实际页码取决于有多少张地图排在前面。所有地图继续使用 `maps/<ID>.yml`，分页由菜单自动处理。

地图配置示例：

```yaml
index: 0
display-name: "<gold>测试地图"
enabled: true
icon: grass_block
world: world
vision-distance: 16

region:
  pos1: [1000, 95, 1000]
  pos2: [1060, 115, 1060]

min-players: 3
max-players: 15

# [x, y, z, yaw, pitch]；数量必须 >= max-players
spawn-points:
  - [1005.5, 100, 1005.5, 0, 0]

meeting:
  trigger-region:
    pos1: [1025, 100, 1025]
    pos2: [1035, 106, 1035]

# 死者（旁观）站在任务点完成任务的读条秒数。
# 不写或写 0 时使用 config.yml 的 dead-task.stand-seconds。
dead-task:
  stand-seconds: 10

tasks:
  # 数据下载/上传每步读条秒数；不写或 0 时用 config.yml 的 tasks.data-transfer-seconds
  data-transfer-seconds: 10
  # 扫描任务读条秒数（任务点 wait-seconds 优先）
  # scan-seconds: 8
  # 检验样本读条秒数（任务点 wait-seconds 优先）
  # sample-seconds: 5
  points:
    - id: wires_1
      type: wires          # password / wires / sequence / data_transfer / swipe / manifold / shields / sample / divert / scan
      category: short      # common / short / long
      area: "餐厅"
      location: [1040, 100, 1010]
      display-name: "修理电线"
    - id: download_a
      type: data_transfer
      category: long
      area: "控制室"
      location: [1050, 100, 1050]
      display-name: "下载数据"
      next-point: upload_b
      # 可选：单独覆盖这个任务点的读条秒数（优先于地图和全局）
      # wait-seconds: 12
    - id: upload_b
      type: data_transfer
      category: long
      area: "仓库"
      location: [1030, 100, 1050]
      next-point: archive_c          # 可以继续串第三段
      display-name: "上传数据"
      # wait-seconds: 8
    - id: archive_c
      type: data_transfer
      category: long
      area: "档案室"
      location: [1015, 100, 1040]
      display-name: "归档数据"
    - id: asteroid_1
      type: asteroid
      category: short
      area: "武器室"
      location: [1035, 100, 1025]
      display-name: "击落陨石"
      # 爆炸特效坐标，可写多条；每次点击陨石轮流选择一条播放
      explosions:
        - [1005, 100, 1035]
        - [1055, 100, 1045]
```

同一类型的多个任务点也可以共用一个 `type`。分组条目与上面的单点条目可以在 `tasks.points` 内混用。每个 `id` 在整张地图内唯一，`next-point` 可以指向任一组或单点中的任务 ID。完整示例见 [test2.yml](src/main/resources/maps/test2.yml)。

```yaml
tasks:
  points:
    - type: wires
      points:
        - id: common_wires
          area: "餐厅"
          location: [1010, 100, 1030]
          category: common
          display-name: "公共维修"
        - id: wires_1
          area: "餐厅"
          location: [1040, 100, 1010]
          category: short
          display-name: "修理电线"
```

```yaml
# 伪装者管道；links 自动双向补全
vents:
  points:
    - id: vent_cafeteria
      display-name: "餐厅管道"   # 不写则显示 id
      location: [15, 64, 50]
      links: [vent_electrical]
    - id: vent_electrical
      display-name: "电力室管道"
      location: [50, 64, 50]
      links: [vent_cafeteria, vent_storage]
    - id: vent_storage
      display-name: "仓库管道"
      location: [85, 64, 50]
      links: [vent_electrical]
```

- `region` 同时是幽灵/存活越界检测范围与个人世界边界。
- `dead-task.stand-seconds` 是该地图死者读条时间；未配置/0 时回退到 `config.yml` 的全局 `dead-task.stand-seconds`。
- `tasks.data-transfer-seconds` 是该地图下载/上传读条时间；任务点还可以用 `wait-seconds`（或 `download-seconds`）单独覆盖。优先级：任务点 > 地图 > 全局 `config.yml`。
- 长任务的起点必须有 `next-point`；终点只被引用，不会被单独分配。
- 开局校验：公共/短/长可用任务点数量不足时，普通开局拒绝；`forcestart` 自动降低本局任务数并广播警告。

---

## 5. 数据库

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
- 中途退出不会立即恢复背包；`inventory_snapshots.restored=0` 作为待恢复标记，下次进服查询并恢复。
- 对局结束时在线玩家恢复快照并标记 `restored=1`；离线玩家保留待恢复标记。
- 服务器启动时把未结束的 `RUNNING` 局标记为 `CRASHED`，并保留玩家记录供未来比对。
- 对局记录、玩家记录、背包快照按 `match-record-retention-days`（默认 30 天）定期清理；启动时立即清理一次，之后每 6 小时清理一次。
- 单线程 `AmongUs-DB` 执行器；WAL、busy_timeout。
- 玩家进入 `AsyncPlayerPreLoginEvent` 时异步预加载（最多等待 3 秒）；游戏逻辑只读缓存。
- 修改后 500ms~1s 合并写入；开局、房主离开时立即写。

### 5.2 玩家状态兜底

- 进服时先查询 `inventory_snapshots` 中该玩家最新的 `restored=0` 记录：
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

## 6. 死者频道方案（重要）

### 6.1 采用的架构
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

### 6.2 频道文件
插件会在 `plugins/TrChat/channels/` 自动创建：
- `AmongUsGame.yml`：`Join/Listen-Permission = amongus.channel.game`，`Always-Listen: true`，`Target: ALL`，`Proxy: false`
- `AmongUsDead.yml`：`Join/Listen-Permission = amongus.channel.dead`，`Always-Listen: true`

并通过 TrChat `ChannelManager.loadChannels(console)` 反射重载（不使用 `Bukkit.dispatchCommand`，避免 Folia onEnable 线程报 “Dispatching command async”）。

### 6.3 misidechat
- misidechat 只对 `trchat.channels` 白名单内的频道生成漂浮文字。
- **不要**把 `AmongUsDead` 加入白名单。
- 如果希望活人对局聊天气泡，可加入 `AmongUsGame`（测试服已配置为 `[Normal, AmongUsGame]`）；死者消息永远不经过 TrChat，因此不会触发气泡。
- 插件启动会检查该白名单，若发现死者频道会告警（`chat.misidechat-guard`）。
- 配置修改后需要重启服务器（misidechat 在启动时读取该列表）。

### 6.4 清理
- 对局结束/退出/插件禁用：撤销临时权限、恢复原频道/默认频道、移除频道监听。
- 玩家进服若不在对局中但 TrChat 残留死者/对局频道：自动重置为默认频道并清理残留权限。
- 对局中重连会按当前存活状态恢复对局频道或死者频道，以及任务显示与权限。

---

## 7. 扩展职业 / 任务

### 职业
1. 实现 `top.arcmc.amongus.role.Role`（id、显示名、阵营、描述、`onAssign/onGameStart/onKill/onMeetingStart/onMeetingEnd/onDeath`）。
2. 在 `RoleRegistry` 构造函数中 `register(new YourRole())`。
3. 当前开局按 `Faction.IMPOSTOR` 分配伪装者；若新增特殊职业，可在 `GameRoom.startMatch` 的角色分配处按设置扩展。

### 任务

当前支持在本仓库中编写并注册新的 Java 任务。地图加载器使用编译时的任务类型白名单，因此独立扩展插件即使调用了公开的 `taskRegistry().register(...)`，新 ID 也需要加入主插件的白名单，才能写进地图。

| 接口 | 用途 |
|---|---|
| [`Task`](src/main/java/top/arcmc/amongus/task/Task.java) | `id()` 返回全局唯一的任务类型 ID，`displayName()` 返回类型名称，`open(player, context)` 打开小游戏。地图任务列表使用各点的 `display-name`。 |
| [`TaskGui`](src/main/java/top/arcmc/amongus/gui/TaskGui.java) | 提供箱子界面的打开、点击和拖拽处理。实现 `size()`、`title()`、`populate()`、`handleClick()`。用 `putButton()` 放置带点击音效的按钮，通过 `refresh()` 更新当前菜单，在 `onClose()` 取消该菜单自己的计时器。 |
| [`TaskContext`](src/main/java/top/arcmc/amongus/task/TaskContext.java) | 提供玩家、房间、`messages()`、`scheduler()` 和本次分配的任务。通过 `task().currentPoint()` 取得当前坐标和任务点配置，通过 `task().step()` 区分阶段。 |

每种任务在注册表中复用同一个实例。把点击记录、随机题目等玩家状态放在每次打开时新建的 GUI 中。小游戏通过时调用 `context.advance()`，框架会推进到下一点，或在最后一步结算任务、更新列表和胜利进度。`context.complete()` 会直接完成整项任务，适合明确需要跳过中间阶段的场景。`Task.onComplete()` 和 `Task.onCancel()` 目前是预留方法，任务流程尚未调用它们。

#### 示例任务「校准面板」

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

1. 在 [`Amongus.onEnable()`](src/main/java/top/arcmc/amongus/Amongus.java) 导入 `AlignPanelTask` 并添加 `taskRegistry.register(new AlignPanelTask());`。
2. 在 [`MapConfigLoader.TASK_TYPES`](src/main/java/top/arcmc/amongus/map/MapConfigLoader.java) 加入 `"align_panel"`。推荐用小写字母和下划线命名，避免复用已有 ID，重复注册会覆盖前一个实现。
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

#### 站桩读条和计时

- 覆盖 `holdTask()` 并返回 `true` 可复用站桩读条。正常交互由框架直接启动读条，自动处理离开、取消和阶段推进。接口仍需实现 `open()`，可参考 [`DataTransferTask`](src/main/java/top/arcmc/amongus/task/impl/DataTransferTask.java)。自定义读条任务可在每个点设置 `wait-seconds`，未设置时沿用数据传输的默认秒数。
- GUI 若需要持续刷新，使用 `context.scheduler()` 的玩家实体调度，在 `TaskGui.onClose()` 清理该界面的调度句柄。需要在关掉窗口后继续计时，可参考 [`SampleTask`](src/main/java/top/arcmc/amongus/task/impl/SampleTask.java) 使用任务管理器保存当前点的计时状态。

#### 任务开发变更记录

- 2026-11-30 起，每新增一个带菜单的 `Task.id()`，必须同步在默认 `config.yml` 加入独立的打开菜单音效。回归测试检查内置菜单任务是否都有配置。纯站桩读条任务没有打开菜单的步骤，沿用各自的读条反馈。

---

## 8. Folia / Paper 线程说明

- 业务代码只调用 `SchedulerAdapter`；`Bukkit.getScheduler()` 仅出现在 `PaperScheduler` 内部。
- 玩家/实体/方块操作在实体调度器或区域调度器；跨区域传送使用 `teleportAsync`。
- GUI 打开/关闭/点击在玩家实体调度器；任务 GUI 点击处理在区域线程。
- `AsyncChatEvent` 在异步线程：只读写并发集合/缓存；`PermissionAttachment`、GameMode、背包等操作切回实体调度器。
- PacketEvents 入站（InteractEntity）在 netty 线程只做映射查找，随后切实体调度器。
- 数据库单线程执行器；异步线程不直接读写 Bukkit 对象。
- 幽灵越界、个人世界边界、任务高亮、BossBar、侧边栏均按上述线程模型执行。

---

### 房间悬浮字与多行文字

默认地图使用下面的列表写法，每个 `- location` 是一处悬浮字，`text` 与 `location` 对齐。可以继续添加更多条；同一处文字用双引号内的 `\n` 换行，也可以用 YAML 的 `|-` 多行块。

```yaml
room-label:
  - location: [1005.5, 103, 1005.5]
    text: "<gold>欢迎来到测试地图 2"
  - location: [1010.5, 103, 1005.5]
    text: "<gold>第一行\n<gray>第二行"
  - location: [1015.5, 103, 1005.5]
    text: |-
      <gold>第一行
      <gray>第二行
```

坐标和世界按实际地图调整。旧的 `room-label: {location: ..., text: ...}` 单项结构及 `room-labels` 列表继续支持；省略 `text` 时显示地图名。

## 9. 测试报告

### 9.1 Folia（Lophine 26.3）
- 启动日志：`调度器=Folia`、`地图=1`、`TrChat 联动已启用 ... channelsReady=true`、`聊天模式: TRCHAT`。
- 假人通过 Lophine Carpet `/player` 创建；4 人开局。
- **开局**：STARTING 冻结（跳跃力归零、移动速度保持 0.100，不再触发 FOV 放大）、ADVENTURE、入场点分配、10 秒后 PLAYING（speed=0.200、slot7=STONE_BUTTON、伪装者 slot8=BONE）；失明/黑暗按倒计时下发 200 tick（10 秒），假人客户端无法做视觉确认。
- **会议冻结**：存活玩家传送回入场点后 speed 仍为 0.200，移动速度属性未被归零，不会造成视角放大。
- **击杀/尸体**：击杀结果 true，尸体数 1，死者 SPECTATOR、背包清空；死者可自由移动并继续做死者任务；死亡位置留下玩家头颅尸体；活人 `canSee(死者)=false`，死者自己 true。
- **越界**：死者/活人传送到 `2000,100,2000` 后 1 秒内被拉回地图内/入场点。
- **任务**：3 crew × 3 任务 = 9 真任务；虚拟实体 24；密码/电线/按序三个 GUI 均通过模拟点击完成；长任务 A 点读条进入 2/2；测试地图 `dead-task.stand-seconds: 10` 已验证：死者传送到任务点后 6 秒仍未完成，12 秒后完成并计入 1/9；随后用 debug 完成任务至 9/9，触发 `任务胜利`、地图释放、实体清 0。
- **会议**：紧急会议 candidates=3，投票 2:1，放逐 Bot2（impostor），`aliveImpostors=0` → 普通人胜利，状态 WAITING。
- **清理**：对局结束玩家恢复 CREATIVE/原速度/空槽位/原位置，尸体/虚拟实体/BossBar/侧边栏清理。

### 9.2 Paper 26.3-231（独立临时服）
- 启动：`调度器=Paper`、`地图=1`、`TrChat 联动已启用 ... channelsReady=true`、SQLite 就绪。
- `amongus debug status` / `list` / `settings example` 在 Paper 控制台正常执行。
- 未在 Paper 上进行完整多假人对局（Paper 无 Lophine `/player` 假人）。

### 9.3 4.7 六项验收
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

---

## 10. 已知问题 / 限制

1. **Lophine 控制台插件命令 bug**：从控制台直接执行本插件命令会触发 `CommandSourceStack.getLevel() == null` 的 NPE（Lophine 平台问题）。请使用：
   `execute in minecraft:overworld run amongus ...`
   或将命令交给玩家执行。Paper 无此问题。
3. **离线模式皮肤**：测试服 `online-mode=false`，尸体头颅皮肤取决于服务端玩家档案；安装 SkinsRestorer 等皮肤插件后效果更好。
4. **旁观模式 GUI**：插件可服务端打开任务 GUI，但旁观客户端右键交互实体不稳定；死者任务默认采用 `AUTO → STAND` 站立读条，已验证。未做真实客户端旁观 GUI 点击测试。
5. **崩溃恢复**：背包/盔甲/副手与基础状态已写入 `inventory_snapshots`；中途退出或崩溃后未重连的玩家会在下次进服时按 `restored=0` 标记恢复。
6. **气泡**：本测试服已把 `AmongUsGame` 加入 misidechat 白名单（`[Normal, AmongUsGame]`），活人对局聊天气泡已启用；迁移到新服务器时需在 misidechat 配置中同步添加并重启。死者气泡已从机制上屏蔽。
7. `debug opentask` 的选择器逻辑有历史遗留问题，当前 debug 代码已改为直接遍历任务；不影响真实右键交互路径。
8. **热重载注意**：PlugManX 等工具热重载时，如果旧 classloader 已失效，可能出现 `NoClassDefFoundError`（例如找不到 `PlayerGameState`）。插件已加入开局异常回滚，不会因此永久锁图；但完整启动/首次部署后建议正常重启一次服务器，之后再使用热重载。

---

## 11. 目录结构（源码）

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

## 12. 测试地图快速搭建（Folia 测试服）

测试服为虚空世界。以下命令在控制台执行（需要先加载区块）：

```mcfunction
execute in minecraft:overworld run fill 1000 99 1000 1060 99 1060 minecraft:smooth_stone
execute in minecraft:overworld run fill 1000 100 1000 1060 105 1000 minecraft:barrier
execute in minecraft:overworld run fill 1000 100 1060 1060 105 1060 minecraft:barrier
execute in minecraft:overworld run fill 1000 100 1000 1000 105 1060 minecraft:barrier
execute in minecraft:overworld run fill 1060 100 1000 1060 105 1060 minecraft:barrier
execute in minecraft:overworld run fill 1025 99 1025 1035 99 1035 minecraft:polished_andesite
execute in minecraft:overworld run time set day
execute in minecraft:overworld run weather clear
forceload add 1000 1000 1060 1060
```

地图配置位于服务器的 `plugins/amongus/maps/`，可参考 `examples/test.yml`。

---

## 13. 致谢

选图菜单、排队表现和部分代码实现借鉴了 MeowsHideAndSeek。感谢项目作者 [WindsorMacmillan](https://github.com/WindsorMacmillan)。

### 俯视地图配置示例

放在每张地图文件顶层，与 `cameras` 同级，旧地图不添加则不启用；不要求配置监控台。源码默认地图和测试服三张地图已附带带注释的点位。

```yaml
map-view:
  enabled: true
  points:
    - id: whole
      room: "全图俯视"
      location: [-129.5, 96, -151.5, 0, 90]
    - id: angled
      room: "反向俯视"
      location: [-129.5, 70, -151.5, 180, 90]
  vent-point: [-129.5, 96, -151.5, 0, 90]
```

`location` / `vent-point` 是眼睛的 `[x, y, z, yaw, pitch]`，`pitch: 90` 垂直向下；横向坐标须在地图区域内，Y 可以高于区域但须在世界高度内。不写 `vent-point` 时用第一个普通俯视点。点位 ID 在各自列表内唯一。根据地图屋顶、尺寸及实际视野调整镜头，插件不移除屋顶方块。光柱通过私人发包显示实体实现，不更改世界、不激活真实信标。查看地图不解除原有玩家实体视距限制。提示文字在 `messages.map-view`，按钮受对局物品保护。
### 俯视地图上的房间名称

在每张地图现有的 `map-view` 下增加 `rooms`。所有条目会以空中悬浮字显示给正在查看地图的本人，普通地图、管道地图、会议地图都可见；退出即清理。门口常驻 `room-label` / `room-labels` 继续独立配置。

```yaml
  rooms:
    # 最简写法：范围不是必填，只给名称和文字坐标即可。
    - name: "<gold><bold>餐厅"
      label-location: [-111.5, -15, -173.5]
      scale: 8.0  # 可选，默认8，允许大于0且不超过16。

    # 可选范围：两个角都填。未写label-location时，放在范围中心上方3格。
    - name: "<gold><bold>医疗室"
      pos1: [-148, -26, -168]
      pos2: [-133, -19, -153]
      # label-location: [-140, -15, -161]  # 可单独覆盖文字位置。
```

`name` 支持 MiniMessage。`id` 可省略；填写时须在列表内唯一，使用小写字母/数字/下划线/连字符。`pos1` 与 `pos2` 是整数方块坐标，范围为可选配置，不限制玩家移动。填写范围时可以省略 `label-location`；未填写范围时必须指定文字坐标。默认地图、test/test2和飞船已补初始点位；飞船合并同房间的门口/南北侧等任务区域，保留14个主要房间名，点位可按实际画面继续调整。
地图位置柱固定沿世界Y轴竖直向上，忽略身体的yaw/pitch；高度限制为1～18格，避免伸过镜头横穿画面。房间名和位置提示的基础字号为8倍，按观看距离继续放大，补偿倍率最高3倍；切换镜头会重新计算。客户端FOV不会发给服务端，插件按高空/广角观看预留字号。各房间可用 `scale` 调整基础大小。地图示例的两个初始镜头均改为正俯视，自由转头仍保留。
下载/上传的打开菜单音效可在全局 `task-menu-open-sounds.data_transfer` 中自定义，默认 `minecraft:block.note_block.bit`，音量0静音；界面文字位于 `messages.task.data-transfer`。存活玩家和关闭自动任务的死者使用此GUI，自动死者任务保持原有自动读秒。开会、死亡、断线或任务失效会清理进度界面和计时器。
