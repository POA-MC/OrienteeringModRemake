# 开发指南

## 环境

| 依赖 | 版本 |
|------|------|
| JDK | 25（Java 编译目标也是 25） |
| Gradle | 使用仓库自带的 wrapper |
| Minecraft | 26.3（由 Loom 下载） |
| Fabric Loader / API | 0.20.1 / 0.167.0+26.3 |
| Kotlin | 2.4.21 |

版本集中在 `gradle.properties`；构建配置在 `build.gradle.kts`。首次构建需要联网下载 Minecraft 与映射。

## 构建与运行

```bash
./gradlew build           # 编译 + 测试 + 打包到 build/libs/
./gradlew test            # 只跑单元测试
./gradlew test --tests '*ClassicRaceTest'   # 单个测试类
./gradlew runClient       # 开发客户端
./gradlew runServer       # 开发专用服务器
```

`build` 会生成 `orienteeringmod-<版本>.jar` 与 sources jar；正式安装还需要 Fabric API 和 Fabric Language Kotlin。
`runClient` / `runServer` 使用仓库下的 `run/` 作为游戏目录。

### 在本机跑示例比赛

```bash
mkdir -p run/.orienteering
cp -R examples/classic-demo run/.orienteering/
```

然后在游戏内执行 `/ORT generate classic-demo`。其余示例（`individual-demo`、`relay-demo`、`team-demo`）
字段见 [README](../README.md) 与 [file-formats.md](file-formats.md)。清理测试数据时删除 `run/.orienteering/`
以及客户端的 `run/config/orienteering*` 即可。

## 测试

测试位于 `src/test/kotlin`，包结构与生产代码镜像，使用 `kotlin.test` + JUnit 4（`TemporaryFolder` 做临时目录）。
测试**不需要**启动 Minecraft，全部基于 `race/`、`map/`、`cartography/` 的纯逻辑。

| 测试类 | 覆盖点 |
|--------|--------|
| `ClassicRaceTest` | 错点补正、漏点不合格、连点合并、限时闭区间、时间格式化 |
| `IndividualMeetTest` | 全点/积分判分、开赛与模式、清人、回溯/死亡/DSQ、传送失败回滚、旧存档迁移、换线 |
| `GroupMeetTest` | 接力交棒与累计、DSQ 后交接、各棒独立赛制、团队最慢用时与分点覆盖、非法名册 |
| `RaceStorageTest` | 生成/载入、重启续赛、统计文件内容、非法配置不替换当前场次、示例配置 |
| `TerrainSurveyTest` | 材质解析、上下采样、间隙着色、边界对齐、四份输出、取消与回滚 |
| `PaperViewTest` | 纸面旋转、缩放锚点、拖拽与边界 |

改动判分、存档格式或制图算法时，**先补测试再改实现**；现有测试大量依赖 `examples/` 下的真实配置，
修改示例 JSON 时要注意同步。

## 代码约定

遵循仓库根目录 `AGENTS.md`：

- Kotlin/Java 使用 4 空格缩进，JSON 使用 2 空格；使用 IntelliJ 默认格式化。
- 类型 `UpperCamelCase`，函数与属性 `lowerCamelCase`，资源 ID `snake_case`
  （如 `orienteeringmod:course_map`、`data/orienteeringmod/loot_table/blocks/...`）。
- 存档键保持稳定：需要改名时用 `@SerialName("旧键")`。
- **面向玩家的消息用中文**（直接写在 `require`、`tell`、`Component.literal` 中），
  **代码注释用英文**，保持简短说明“做什么/为什么”。
- 业务错误用 `require(...)` 抛 `IllegalArgumentException`，在服务端边界交给 `RaceServer.guarded`。
- 比赛数据文件通过 `writeAtomically`（临时文件 + 重命名）落盘，避免半写状态；制图的 staging 目录与首次创建配置文件除外。
- 共享端不得引用客户端类；需要客户端行为时通过 Mixin 或网络包。

## 常见扩展点

### 新增一种路线赛制

1. 在 `CourseType` 增加枚举值和总表列名。
2. 在 `PlayerRun.grade()` 里补充“是否按序”“如何判定完成”“如何计分”。
3. 如需要新配置字段，加到 `RaceCourse` 并写 `@SerialName`、`init` 校验、默认值。
4. 更新 `RaceResult.summaryRow()`（列数）与 `GroupResult`（若赛制可用于组队）。
5. 加测试，更新 [race-engine.md](race-engine.md) 与 [file-formats.md](file-formats.md)。

注意：总表列数变化会影响外部解析工具，属于兼容性变更。

### 新增一个功能方块/站点

1. 在 `Station` 增加枚举与注册名。
2. `Stations.register()` 会自动注册方块、物品并加入创造标签；特殊方块（需要 BlockEntity）参照
   `CheckpointBlock` 单独实现。
3. 在 `RaceServer.useRaceStation` 增加分支，返回聊天栏文本。
4. 补 `assets/orienteeringmod/blockstates|models|items`、`data/.../loot_table/blocks`、两种语言的 `lang`。
5. 如果方块有状态，补 BlockEntity 的 `saveAdditional` / `loadAdditional` / 更新包。

### 新增 `/ORT` 子命令

在 `RaceCommands` 中：

```kotlin
root.then(managementCommand("myCommand") { source, race -> "完成" })
// 或
root.then(playerCommand("myPlayerCommand") { player, race -> "完成" })
```

`withFeedback` 会统一处理成功/失败消息；需要自定义参数时参考 `courseArgument` / `raceNames` 的补全写法。

### 新增服务端 → 客户端状态

1. 定义实现 `CustomPacketPayload` 的 data class 与 `StreamCodec`。
2. 在对应 `register()` 里 `PayloadTypeRegistry.clientboundPlay().register(...)`。
3. 服务端用 `ServerPlayNetworking.send`，发送前用 `canSend` 判断客户端是否安装。
4. 客户端 `ClientPlayNetworking.registerGlobalReceiver` 接收，并注意断线时重置状态。
5. 大包（如图片）用 `registerLarge` 并设置合理上限。

### 修改客户端渲染

- 尽量通过 `HeldCourseMaps` / `RaceHud` 暴露的静态方法接入，Mixin 只做转发。
- 新 Mixin 要同时加到 `src/client/resources/orienteeringmod.client.mixins.json`（客户端）或
  `src/main/resources/orienteeringmod.mixins.json`（双端）。
- 注入点优先选稳定方法；升级 Minecraft 版本后需要重新核对描述符（`Lnet/minecraft/...;`）。

### 修改存档结构

1. 提升 `RoundDefinition.format`，并在 `RaceStorage.load` 增加迁移分支。
2. 玩家文件的新字段给默认值，旧文件才能继续读取。
3. 写测试模拟旧格式（参考 `stageOneFiles...`、`stageTwo...`）。
4. 更新 [file-formats.md](file-formats.md)。

## 调试

- **日志**：`orienteeringmod`（通用）、`orienteeringmod.maps`、`orienteeringmod.cartography`、`orienteeringmod.hud`、
  `orienteeringmod.track`。多数业务失败只发给玩家，文件/IO 错误才进日志。
- **比赛状态**：`/ORT stat` 导出总表与明细，能快速确认计时、罚时、分段是否符合预期。
- **场次目录**：`.orienteering/<比赛名>/rounds/<uuid>/` 保存比赛规则快照、设置与每名玩家的完整记录，
  可以手动比对或复制出来复现。
- **网络包**：`NavigationState` 每 20 tick 发送；HUD 不显示时先确认服务端是否有活动场次、玩家是否有 `run`。
- **地图不显示**：确认 `maps/` 中存在以路线名开头的图片、文件名大小写、图片尺寸（每边 ≤ 4096）与格式；
  领取时聊天栏会列出被跳过的文件与原因。
- **制图失败**：按提示先探索缺失区块；输出目录权限与磁盘空间也会导致失败，失败时旧文件不会被破坏。

## 提交与 CI

- 提交信息用简短祈使句，如 `Preserve split times after reload`。
- PR 描述行为变化、关联 issue，并列出跑过的测试或演示步骤；HUD/地图渲染变更附截图。
- GitHub Actions（`.github/workflows/build.yml`）在 push 与 PR 上使用 JDK 25 执行 `./gradlew build`，
  并上传 `build/libs/` 产物。

### 合并前自查

- [ ] `./gradlew build` 通过。
- [ ] 判分/存档/制图改动补充了测试。
- [ ] 示例比赛仍能 `generate` 并跑通（至少 `classic-demo`）。
- [ ] 共享端没有引用 `client` 包。
- [ ] 玩家可见文案已补 `zh_cn.json` / `en_us.json`（如果是组件翻译键）。
- [ ] 相关文档与 JSON 字段说明已更新。
