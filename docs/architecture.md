# 代码结构与总体架构

## 技术栈

| 项       | 值                                                     |
|----------|--------------------------------------------------------|
| 游戏版本 | Minecraft Java 26.3                                    |
| 模组框架 | Fabric Loader 0.20.1 + Fabric API 0.167.0+26.3         |
| 语言     | Kotlin 2.4.21（`kotlinx.serialization`）+ Java 25      |
| 构建     | Gradle + Fabric Loom（`splitEnvironmentSourceSets()`） |
| 测试     | `kotlin.test` + JUnit 4                                |
| 模组 ID  | `orienteeringmod`                                      |

构建脚本见 `build.gradle.kts`，版本号集中在 `gradle.properties`。Loom 开启了源码集拆分，因此有 `src/main`（双端共享、
专服加载）和 `src/client`（仅客户端）两套代码；`fabric.mod.json` 分别声明了 `main` 与 `client` 入口和两份 Mixin 配置。

## 分层与依赖方向

```
        ┌──────────────────────────────┐
        │        client（仅客户端）      │
        │ 纹理 / 投影渲染 / HUD / 轨迹   │
        └──────────────┬───────────────┘
                       │ 可以依赖 main
        ┌──────────────▼───────────────┐
        │         main（双端共享）       │
        │  race（纯逻辑）                │
        │  map（纯几何）                 │
        │  game（服务端玩法）            │
        │  cartography（单机制图）       │
        └──────────────────────────────┘
```

关键约束：

- **`src/main` 里的代码不能引用 `src/client` 的任何类**，否则专用服务器启动时会 `NoClassDefFoundError`。
  HUD、屏幕、渲染、纹理一律放在 `src/client`。
- `race/`、`map/` 不依赖 Minecraft 类，是可以在普通 JVM 上直接测试的纯 Kotlin 逻辑。判分、存档、名册的回归测试都建立在这两个包上。
- `game/` 负责把 `race/` 的规则接到方块、命令、事件和网络包上。它只在服务端线程运行。
- `cartography/` 虽然放在 `main`，但命令入口要求单机且未开放局域网，实际只在集成服务器里使用。

## 包与类职责

### `com.poamc.orienteeringmod`（入口）

| 文件                 | 职责                                                                                                           |
|----------------------|----------------------------------------------------------------------------------------------------------------|
| `OrienteeringMod.kt` | 通用入口。依次注册方块/物品、地图网络包、工具物品、赛事服务端事件、制图任务；提供 `id(path)` 生成命名空间 ID。 |

### `race/`：赛事领域逻辑（纯 Kotlin）

| 文件             | 职责                                                                                                                                                                                                                  |
|------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `RaceRules.kt`   | 所有可序列化的配置与运行数据：`MatchType`、`CourseType`、`WorldMode`、`DeathPolicy`、`RaceCourse`、`RaceMatch`、`RacePosition`、`Punch`、`BackRecord`、`DeathRecord`、`PlayerRun`，以及判分核心 `PlayerRun.grade()`。 |
| `RaceSession.kt` | 一场比赛（一个 round）的运行时状态与全部状态变更：出发、打卡、冲线、回溯、死亡、换线、开赛、清空、导出。                                                                                                              |
| `RaceStorage.kt` | 场次目录的读写与迁移：`generate`、`load`、`newRound`、原子写、文件名校验。                                                                                                                                            |
| `RaceRoster.kt`  | 解析 `roster.json`，把个人/接力队/团队展开成 `RaceGroup` + `RosterMember`，并提供按玩家查队伍、查路线。                                                                                                               |
| `RaceResult.kt`  | 单人成绩的文本化：主站成绩单、总表行、分段行、回溯行。                                                                                                                                                                |
| `GroupResult.kt` | 接力/团队成绩的统计与文本化：合格棒数、最慢用时、分点缺失、队员明细。                                                                                                                                                 |

### `game/`：服务端玩法

| 文件                  | 职责                                                                                                                                                                                       |
|-----------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `RaceServer.kt`       | 服务端总入口。持有 `active: RaceSession`，提供 `storage()`、`session()`、`activate()`、`guarded()`，并分发起始点/检查点/终点/主站/领取台的交互。同时定义 `ServerPlayer` 的传送与坐标扩展。 |
| `Stations.kt`         | 五种功能方块与物品的注册，`StationBlock`、`CheckpointBlock`、`CheckpointEntity`（保存点号）。                                                                                              |
| `CheckpointEditor.kt` | 检查点编号对话框，权限校验与 `/ORT setPoint` 的实际赋值。                                                                                                                                  |
| `RaceCommands.kt`     | `/ORT` 命令树：生成/载入/开关赛/模式/清人/统计/换线/传送/编号/制图。                                                                                                                       |
| `RaceEnvironment.kt`  | 每 tick 的环境规则：准入踢人、旁观/冒险模式、固定饥饿、夜视、摔落伤害、死亡与重生。                                                                                                        |
| `RaceNavigation.kt`   | 定义 `NavigationState` 网络包，按 tick 向在途选手同步比赛状态（用于 HUD 和轨迹）。                                                                                                         |
| `CourseMaps.kt`       | 路线图物品与纹理服务：读取 `maps/`、JPEG 转 PNG、摘要缓存、按需下发、领取逻辑。                                                                                                            |
| `RaceTools.kt`        | 赛事铲（边赛边清障、2400 tick 冷却）与日出时钟两个物品。                                                                                                                                   |

### `cartography/`：单机制图

| 文件               | 职责                                                                                                                                  |
|--------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| `TerrainSurvey.kt` | 配置模型（`SketchConfig`、`MaterialColor`）、扫描区域（`SketchRegion`）、方块材质（`TerrainMaterial`）与逐列采样（`TerrainSurvey`）。 |
| `BlockPalette.kt`  | 把方块名/标签/旧版别名解析成 `TerrainMaterial`，构建整张注册表的查表。                                                                |
| `SketchChunks.kt`  | 读取区块：优先已加载区块，否则从区域文件反序列化（不会加载或生成区块）。                                                              |
| `TerrainSketch.kt` | 命令入口与任务调度：校验单机环境、解析配置、按 tick 推进 `SurveyJob`。                                                                |
| `SketchExport.kt`  | 在临时目录生成四个输出文件，成功后整体替换旧文件，失败回滚。                                                                          |
| `TerrainImages.kt` | 等高线绘制与高程图（含图例）。                                                                                                        |

### `map/`：纸张几何

| 文件           | 职责                                                                                                                                      |
|----------------|-------------------------------------------------------------------------------------------------------------------------------------------|
| `PaperView.kt` | `PaperPoint`（左上角原点的方形纸面坐标）与 `PaperView`（旋转、1–32 倍缩放、平移、边界钳制）。双手、物品图标和读图界面共用同一份视图状态。 |

### `client/`：客户端

| 文件                       | 职责                                                                               |
|----------------------------|------------------------------------------------------------------------------------|
| `OrienteeringModClient.kt` | 客户端入口，注册纹理、HUD、按键。                                                  |
| `CourseMapTextures.kt`     | 请求/接收地图纹理，校验摘要，补齐正方形纸面，维护 LRU 纹理与缩略图缓存。           |
| `HeldCourseMaps.kt`        | 手持地图的屏幕投影（`ProjectedPaper`）、第一人称纸面渲染、物品图标、单手持图适配。 |
| `MapInspectionScreen.kt`   | H 键打开的透明界面：光标解锁、拖动、滚轮缩放；同时定义全部按键绑定。               |
| `RaceHud.kt`               | 比赛计时、积分赛时钟、指北针、准星目标名称，以及指北针偏好持久化。                 |
| `RaceTrack.kt`             | 客户端轨迹日志（二进制追加写）与轨迹 PNG 导出（`TrackImage`）。                    |

### Mixin

| 文件                                           | 目标                               | 作用                                                                                               |
|------------------------------------------------|------------------------------------|----------------------------------------------------------------------------------------------------|
| `main/.../mixin/CommandSourceAccessor.java`    | `CommandSourceStack`               | 读取 `source` 字段，区分控制台、玩家与重定向来源。                                                 |
| `client/.../mixin/CourseMapPoseMixin.java`     | `FirstPersonHandsAndItemsRenderer` | 每帧清空投影缓存；单手持图时缩放并靠边；用自定义渲染替换原版地图渲染；让路线图使用“双手持图”姿势。 |
| `client/.../mixin/CourseMapStateMixin.java`    | `FirstPersonHandsAndItems`         | 把路线图纹理写入原版 `MapRenderState`。                                                            |
| `client/.../mixin/CourseMapIconMixin.java`     | `GuiGraphicsExtractor`             | 用路线图自己的旋转/缩放绘制物品栏图标。                                                            |
| `client/.../mixin/HandProjectionAccessor.java` | `GameRenderer`                     | 读取 `hudProjection`，用于把纸面换算到屏幕坐标。                                                   |

## 启动流程

### 专用服务器 / 集成服务器

```
Fabric 加载 OrienteeringMod.onInitialize()
  ├─ Stations.register()                 注册 5 种方块、物品、检查点 BlockEntity
  ├─ CourseMaps.register()               注册 map_request / map_image 包与服务端处理器
  ├─ RaceTools.register()                注册赛事铲、日出时钟、冷却 attachment
  ├─ RaceServer.register()
  │    ├─ SERVER_STARTED: 读取 config/orienteering.cfg
  │    │                  单机且存在 <世界名>/current-round 时自动载入场次
  │    ├─ SERVER_STOPPED: active = null
  │    └─ RaceCommands / RaceEnvironment / RaceNavigation 注册
  └─ TerrainSketch.register()            tick 推进与 SERVER_STOPPING 取消
```

`RaceServer.activate()` 是切换当前场次的唯一入口，切换后会重新计算所有在线玩家的角色并重发导航状态。

### 客户端

```
OrienteeringModClient.onInitializeClient()
  ├─ CourseMapTextures.register()    tick 请求手持/背包地图纹理，接收图片，断线清缓存
  ├─ RaceHud.register()              接收 NavigationState，注册 HUD 元素，恢复指北针偏好
  └─ NavigationKeys.register()       H/J/K/U/I 按键
```

## 运行时数据流

### 一次打卡

```
玩家右键检查点方块
  → StationBlock.useWithoutItem
  → RaceServer.use(kind, player, pos)
  → useRaceStation: 读取 CheckpointEntity.code
  → RaceSession.punch(uuid, code, tick, position)
  → saveRun: 先写 rounds/<id>/players/<uuid>.json
  → 返回聊天反馈“打卡 31”
```

任何对 `PlayerRun` 的写操作都走 `RaceSession.saveRun`：**先持久化，再执行传送等副作用**；副作用抛异常时回滚内存与磁盘状态，
避免“传送失败却消耗了一次出发/罚时”。

### 一次成绩查询

```
玩家右键成绩主站（main_station）
  → RaceServer.use(RESULTS)
  → RaceSession.gradeStrip(uuid, name)
      ├─ 单人：RaceResult.of() → PlayerRun.grade()
      └─ 组队：GroupResult（汇总本队各棒/各队员）
  → 写出 .orienteering/<比赛名>_<玩家名>[_teammatch].txt
  → RaceNavigation.send(player, export = true)   通知客户端导出轨迹
  → 聊天栏返回成绩文本
```

### 路线图下发

```
服务端 CourseMaps.give()  读取 <比赛>/maps/ 中前缀匹配的图片
  → 转成 PNG、计算 SHA-256、缓存到 .orienteering/.map-images/<hash>.png
  → 发放带 map_image 组件的 course_map 物品
客户端 tick 发现手持/背包有该组件
  → MapRequest(hash) → 服务端校验背包确实持有 → MapImage(bytes)
  → 校验 PNG 与摘要 → 建纹理、建 PaperView → HUD/手持渲染
```

## 关键设计约定

1. **单一状态源**：所有比赛状态都在 `RaceSession` 及其 `players` 表里，方块和命令只是入口；`RaceServer.active` 指向当前场次。
2. **错误即反馈**：领域层用 `require(...)` 抛 `IllegalArgumentException`（消息为中文，直接展示给玩家），
   服务端边界用 `RaceServer.guarded {}` 捕获并转成聊天栏提示。
3. **原子写**：比赛存档、成绩单、统计文件与地图缓存通过 `writeAtomically`（临时文件 + 重命名）落盘；
   制图导出先写临时目录，成功后整体替换。
4. **场次隔离**：每次 `generate` / `clearPlayers` 都新建 `rounds/<UUID>/`，通过 `current-round` 指针切换；
   旧场次文件保留，便于回溯，也让失败的新建不会破坏当前比赛。
5. **服务端时钟**：比赛计时统一使用主世界 `gameTime`（`ServerPlayer.raceTick()`），单位为 tick，展示时除以 2 得到 0.1 秒。
6. **双端解耦**：共享端只发“状态”（`NavigationState`）和“图片字节”（`MapImage`），渲染与交互全部由客户端决定。
7. **资源 ID 使用 snake_case**，与存档 JSON 的键保持稳定；重命名 Kotlin 属性时用 `@SerialName` 保留旧键（如 `cplist`）。
