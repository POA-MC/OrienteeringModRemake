# 开发文档

本目录介绍 OrienteeringMod 的内部实现：整体代码结构、赛事判分、服务端与客户端逻辑、制图功能、文件格式和开发约定。
文档以仓库当前代码为准（Fabric / Minecraft 26.3 重写版）。

> 玩家向的使用说明（如何搭场地、如何举办示例比赛）保留在仓库根目录的 [README.md](../README.md)，本文档不重复。

## 文档索引

| 文档                                     | 内容                                                              |
|------------------------------------------|-------------------------------------------------------------------|
| [architecture.md](architecture.md)       | 工程结构、源码集划分、包与类职责、启动流程、运行时数据流          |
| [race-engine.md](race-engine.md)         | 赛事领域模型、判分算法、场次生命周期、名册与权限、存档与迁移      |
| [server-gameplay.md](server-gameplay.md) | 站点方块、交互流程、`/ORT` 命令、环境规则、导航同步、地图分发     |
| [client.md](client.md)                   | 客户端纹理管线、手持地图投影、读图界面、HUD、轨迹导出、Mixin      |
| [cartography.md](cartography.md)         | 制图配置、扫描流水线、采样算法、四份输出文件                      |
| [file-formats.md](file-formats.md)       | 目录布局、`matchseed.json`、`roster.json`、场次存档、统计文件字段 |
| [development.md](development.md)         | 构建与运行、测试、代码约定、常见扩展点、调试方法                  |

## 项目概览

模组把定向越野搬进 Minecraft：组织者用功能方块和 JSON 配置一块场地，选手领取路线图、按顺序（或自选顺序）打卡、冲线，
再到成绩主站查看分段用时；组织者可用 `/ORT stat` 导出总表与明细。此外提供单机制图命令，把地形导出为 PNG 与 CSV 底图。

## 术语表

| 文档用语   | 代码/字段                           | 说明                                          |
|------------|-------------------------------------|-----------------------------------------------|
| 比赛、赛事 | `RaceMatch` / `matchseed.json`      | 手工维护的规则与路线集合，包含多场“场次”      |
| 场次、轮次 | round / `RaceSession`               | 一次生成产生的独立记录，位于 `rounds/<uuid>/` |
| 一次出发   | `PlayerRun` / attempt               | 从打起点到冲线（或被取消资格）的一次完整尝试  |
| 路线       | course / `RaceCourse`               | 点号序列与判分方式；选手按路线领图            |
| 打卡       | punch / `Punch`                     | 右键检查点记录点号与时刻                      |
| 冲线       | finish                              | 右键终点，停止计时并回赛事中心                |
| 主站       | results station                     | 右键生成成绩单并触发轨迹导出                  |
| 回溯       | back / `BackRecord`                 | `/ORT back`，回到最后打卡点并加罚             |
| 分点       | shared checkpoint / `partitionedcp` | 团队赛中由不同队员分担的检查点                |

## 功能清单

- **三种个人赛制**：经典赛（按序打卡）、全点赛（全部打完、顺序自选）、积分赛（按点值计分、可超时罚分）。
- **两种组队赛制**：接力赛（按棒次依次出发、累计各棒用时并统计合格棒数）、团队赛（共用路线 + 分点覆盖、取最慢队员用时）。
- **完整比赛流程**：生成/载入场次、开放出发、领取地图、打卡、冲线、主站查分、导出统计、清空重赛。
- **路线图系统**：服务端按路线名前缀发放 PNG/JPEG，客户端按 SHA-256 拉取纹理，支持旋转、缩放、拖动与双手各持一张。
- **HUD 与导航**：比赛用时、指北针、准星指向站点的名称与点号。
- **轨迹记录**：客户端每 10 tick 采样，冲线后在主站导出速度着色轨迹 PNG。
- **场地工具**：检查点编号对话框、赛事铲（清障）、日出时钟（调整时间）。
- **环境规则**：冒险/旁观模式、死亡罚时或取消资格、回溯罚时、饥饿固定、夜视、自定义摔落伤害。
- **单机制图**：按配置扫描已生成区块，导出地面图、植被图、高程图与高程 CSV。

## 模块总览

```
src/
├── main/                         # 双端共享（专服也会加载）
│   ├── kotlin/.../race/          # 纯逻辑：配置模型、判分、场次、存档、名册、成绩
│   ├── kotlin/.../game/          # 服务端玩法：方块、命令、环境、导航、地图、工具
│   ├── kotlin/.../cartography/   # 制图：配置、扫描、图像与导出
│   ├── kotlin/.../map/           # 纸张坐标与视图变换（无 MC 依赖）
│   ├── kotlin/.../OrienteeringMod.kt
│   ├── java/.../mixin/           # 双端共享 Mixin
│   └── resources/                # fabric.mod.json、方块模型、语言文件、战利品表
├── client/                       # 仅客户端
│   ├── kotlin/.../client/        # 纹理、投影渲染、HUD、读图界面、轨迹
│   ├── java/.../client/mixin/    # 客户端 Mixin
│   └── resources/                # 客户端 Mixin 配置
└── test/kotlin/...               # 判分、存档、名册、制图、纸张视图的单元测试
```

## 建议阅读顺序

1. 先看 [architecture.md](architecture.md) 建立全局印象，了解哪些类在共享端、哪些只在客户端。
2. 想改判分或赛制，看 [race-engine.md](race-engine.md)。
3. 想改方块、命令或比赛流程，看 [server-gameplay.md](server-gameplay.md)。
4. 想改地图显示、HUD、轨迹，看 [client.md](client.md)。
5. 想改制图，看 [cartography.md](cartography.md)。
6. 需要查 JSON 字段或输出列，直接查 [file-formats.md](file-formats.md)。
7. 动手前过一遍 [development.md](development.md) 的约定与测试要求。
