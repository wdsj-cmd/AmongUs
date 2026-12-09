# 地图制作与配置

[← 项目首页](../../README.md) · [文档导航](README.md)

## 地图配置（`maps/<ID>.yml`）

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

同一类型的多个任务点也可以共用一个 `type`。分组条目与上面的单点条目可以在 `tasks.points` 内混用。每个 `id` 在整张地图内唯一，`next-point` 可以指向任一组或单点中的任务 ID。完整示例见 [test2.yml](../../src/main/resources/maps/test2.yml)。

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

## 房间悬浮字与多行文字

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

## 俯视地图配置示例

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

## 俯视地图上的房间名称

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


## 测试地图快速搭建（Folia 测试服）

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

管道的offset.X/Z同时对齐门板和人物；人物脚部Y仍取location.Y，offset.Y仅调整门板/点击高度。上传下载GUI关闭会中断当前阶段，时长仍使用任务点、地图、全局配置的优先级。
