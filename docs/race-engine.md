# 赛事核心实现

`race/` 包是模组的心脏：只依赖 Kotlin 标准库与 `kotlinx.serialization`，不引用任何 Minecraft 类，
因此可以脱离游戏运行单元测试。服务端玩法层（`game/`）和统计输出都建立在它之上。

## 领域模型

### 枚举

| 类型 | 取值 | 含义 |
|------|------|------|
| `MatchType` | `SINGLE` / `RELAY` / `TEAM` | 个人赛、接力赛、团队赛。组队赛必须启用名册。 |
| `CourseType` | `CLASSIC` / `FULL_POINT` / `SCORE` / `TEAM` | 经典（按序）、全点（全打、无序）、积分、团队共用路线。 |
| `WorldMode` | `TRAINING` / `MATCH` / `ADMIN` | 训练可重复出发；正式每人一次；管理模式下所有人可执行组织者命令。 |
| `DeathPolicy` | `PENALTY` / `ABORT` | 死亡罚时继续，或死亡即取消资格。 |
| `PenaltyCause` | `DEATH` / `STUCK` | 明细里区分真死亡与 `/ORT stuck`。 |

### 配置对象

`RaceMatch` 对应 `matchseed.json`，在 `init` 中完成全部校验：版本必须为 4、组队赛必须启用名册、
`team` 路线只能用于团队赛、文件名安全、`spawn` 三个分量、罚时非负、管理员与旁观者不重叠、路线名唯一、
默认路线存在。

`RaceCourse` 对应一条路线：

- `checkpoints`（JSON `cplist`）：点号序列，0–999。
- `type`（`coursetype`）：决定判分方式。
- `minutes`（`validtime`）：限时分钟数。
- `start` / `teleportToStart`（`needteleport`）：起点坐标，以及出发时是否强制传送。
- `welcome`：出发时附带的欢迎语。
- `defaultScores` / `scores`（`defaultscoresetting` / `scorelist`）：积分赛点值，默认为点号整除 10。
- `overtimeMinutes` / `pointsPerOvertimeMinute`（`overtimepermit` / `overtimepenalty`）：积分赛允许的超时分钟数与每分钟扣分。
- `sharedCheckpoints`（`partitionedcp`）：团队赛的分点集合。

### 运行数据

`PlayerRun` 记录一次出发的完整事实：

```kotlin
playerName, courseName, startTick, punches, finishTick,
startPosition, deaths, backs, aborted, pendingRespawn,
deathRecords, attemptId
```

- `punch(code, tick, position)` 追加打卡；冲线后拒绝再打。
- `finish(tick)` 只允许调用一次。
- `recordDeath(tick, position, cause)` 同时累加计数与明细。
- `attemptId` 为每次出发生成，用于区分同一客户端的多次轨迹。

`RaceSession` 维护 `Map<UUID, PlayerEntry>`，其中 `PlayerEntry = (assignedCourse, run)`；
`groupRunnerIds` 额外保存“名册名 → UUID”，让离线选手仍占住接力/团队名额。

## 判分算法：`PlayerRun.grade()`

入口：

```kotlin
run.grade(course, deathMinutes = match.deathMinutes, backMinutes = match.backPenalty): RaceGrade?
```

未冲线（`finishTick == null`）时返回 `null`。已冲线或被取消资格时按下列步骤计算。

### 1. 逐次打卡生成分段

维护 `accepted`（已接受的有序点数）、`visitedIndices`（无序赛制已访问的路线下标）、`previousTick`。

对每个 `Punch`：

1. `elapsed = max(0, tick - previousTick)`，并更新 `previousTick`。
2. **重复点击合并**：若与上一段点号相同且间隔 `< 20` tick，把这段耗时 `elapsed / 2` 累加到上一段，不再新增分段。
   这处理玩家连点造成的抖动。
3. 判定本次是否正确：
   - 有序赛制（`CLASSIC` / `TEAM`）：`course.checkpoints[accepted] == code`，正确则 `accepted++`。
   - 无序赛制（`FULL_POINT` / `SCORE`）：`code` 在路线中且该下标首次出现。重复打同一个点不再计分/计正确。
4. 追加 `Split(code, elapsed / 2, correct)`。注意 1 tick = 1/20 秒，所以 `tick / 2` 得到 0.1 秒单位。

错误打卡不会中断后续判分：经典赛里多打的点记为 `×`，但下一个正确点仍可继续。

### 2. 收尾分段

- 未取消资格：追加 `Split(null, (finishTick - previousTick) / 2, complete)`，即最后一点到终点的一段（显示为 `EN`）。
  它的 `correct` 直接表示整条路线是否完整。
- 被取消资格（`aborted`）：没有终点段，原始计时停在最后一次打卡（旧版 4.7 语义），总成绩必然不合格。

### 3. 时间与罚时

```
raw   = (stopTick - startTick) / 2                     // 0.1 秒
total = raw + 600 * (deaths * deathMinutes + backs.size * backPenalty)
```

`600` = 每分钟的 0.1 秒数。死亡与回溯都按整分钟加罚。

### 4. 合格与积分

```
limit   = course.minutes * 600
allowed = if (SCORE) limit + course.overtimeMinutes * 600 else limit
complete = SCORE || accepted == course.checkpoints.size
qualified = !aborted && complete && total <= allowed
```

限时判定是**闭区间**：恰好等于限时算合格，超过 0.1 秒即不合格（有测试覆盖）。

积分赛：

```
overtime = max(0, total - limit)
points   = Σ course.pointsAt(visitedIndices)
score    = points - ceil(overtime / 600) * pointsPerOvertimeMinute
```

注意：

- 超时扣分从 `limit` 开始算，而不是从 `allowed` 开始；`overtimepermit` 只是放宽“是否合格”的上限。
- 点数只统计“正确且首次”的点，未知点号不影响得分。
- 扣分可能把分数打成负数。
- `pointsAt(i)`：`defaultscoresetting=true`（默认）时取 `点号 / 10`，否则取 `scorelist[i]`。

### 5. 结果对象

```kotlin
data class RaceGrade(
    val splits: List<Split>,     // 每段：点号（null=终点）、0.1 秒、是否正确
    val rawTenths: Long,         // 未加罚时的净用时
    val totalTenths: Long,       // 加罚时后的成绩
    val qualified: Boolean,
    val score: Long?             // 仅积分赛
)
```

## 成绩输出

### 主站成绩单

`RaceSession.gradeStrip()` 根据赛制分流：

- **个人赛**：`RaceResult.of(match, run)` → `strip()`。第一行比赛名，第二行
  `玩家 · 路线 · 总用时 · 合格/不合格/取消资格（DSQ）`，有罚时时补一行原始用时与次数，积分赛补一行积分，
  之后逐段列出分段与标记，末尾附回溯明细。写入文件时分段与回溯明细保持 `\t` 分隔；返回给聊天栏的版本改用
  ` · ` 分隔（避免 Minecraft 聊天字体把 `\t` 渲染为 `HT` 控制符）。
- **组队赛**：`GroupResult`。聊天栏只展示自己的分段（同样不含 `\t`），写入文件时包含全队各棒/各队员。
  团队赛文件后缀 `_teammatch`；接力赛按查询者名字命名。

文件写在 `.orienteering/<比赛名>_<玩家名>[_teammatch].txt`，与比赛目录同级。

### `/ORT stat`

`RaceSession.exportStatistics()`：

- `0_stat.txt` 总表
  - 个人赛：每个**已冲线**的选手一行，9 列；积分赛追加第 10 列分数。
  - 组队赛：每队一行，3 列（队名、合格棒数或 `T/F`、累计用时）。
- `1_statdetail.txt` 明细
  - 个人赛：每个已结束的选手一行分段，行尾保留制表符。
  - 组队赛：不写分段行（分段保存在各自的主站成绩单中），只保留空行与回溯记录。
  - 末尾统一写 `# Back records`、列头与所有选手（含在途）的回溯记录。

字段定义见 [file-formats.md](file-formats.md#统计文件)。

## 场次生命周期

```
generate(name) ──► 创建 rounds/<uuid>/ ──► 写 match.json / settings.json / players/*
                                   └────► 最后写 current-round（提交点）

load(name) ──► 读 current-round ──► 读 match.json ──► 读 settings.json ──► 读 players/*.json
```

- `generate` 从比赛目录读取 `matchseed.json`，启用名册时再读 `roster.json`；任何校验失败都会在写 `current-round`
  之前抛出，因此**不会破坏当前场次**。
- `newRound` 复用同一套提交顺序，`clearPlayers` 也走它。
- `load` 支持格式 1–3，见下节。

### 运行期状态变更

| 方法 | 前置条件与行为 |
|------|----------------|
| `setOpen(open)` | 仅 `announcestart=true` 的场次可用；写 `settings.json`。 |
| `cycleMode()` | `training → match → admin → training`，写 `settings.json`。 |
| `changeCourse(...)` | 仅个人赛。管理员随时可换；选手自己换要求“不在途”，且满足“是组织者”或“未启用名册且非正式模式”。在途换线保留起跑时间、打卡与罚时，按新路线判分；已结束的换线只影响下次出发。 |
| `start(...)` | 文件名校验、路线解析、已开放、正式模式只能出发一次、队伍名额检查、接力交接检查（所有更早的棒次已结束、所有更晚的棒次未出发）；`needteleport` 时以路线 `start` 为准并调用传送回调。成功后写入 `attemptId`。 |
| `punch(...)` | 必须有在途记录。 |
| `finish(...)` | 结束计时并执行“回赛事中心”回调。 |
| `back(...)` | 目标依次为：最后一次打卡（若记录了坐标）→ 起跑位置（若记录）→ 路线起点（`needteleport`）→ 赛事中心 `spawn`。增加一条 `BackRecord` 并传送。 |
| `stuck(...)` | 在途时记一次 `STUCK` 死亡并加罚；赛外只传送。 |
| `died(...)` | `PENALTY` 记录死亡并设置 `pendingRespawn`；`ABORT` 直接置 `aborted=true`、`finishTick=tick`。 |
| `respawned(...)` | 清除 `pendingRespawn`。 |
| `clearPlayers()` | 归档当前 round，新建 round，保留路线分配与模式/开赛状态。 |
| `gradeStrip(...)` | 见上节；未冲线的个人赛查询会报错。 |
| `exportStatistics()` | 见上节；返回总表行数。 |

### `saveRun` 的一致性策略

所有变更都经过 `saveRun(player, run, move)`：

1. 先写 `players/<uuid>.json`；
2. 再执行 `move()`（传送、回中心等）；
3. `move` 抛 `RuntimeException` 时恢复旧记录；若此前没有任何记录则删除新文件。

因此“维度未加载导致传送失败”不会白白消耗一次出发或一次罚时，测试
`rejectedTeleportLeavesNoBackPenaltyOrFinish` 覆盖了这一点。

## 权限与名册

```kotlin
organizer(name, operator) =
    name !in spectators && (operator || name in admins || mode == ADMIN)

admitted(name, operator) =
    !useRoster || name in roster || name in spectators || organizer(...)
```

- 专服在玩家加入时调用 `admitted`，不通过则直接断开连接；单机不踢人，但换线/出发会失败。
- 旁观者强制旁观模式，且没有参赛路线。
- 组织者可以开赛、清人、统计、给别人换线，并在 `ADMIN` 模式下获得这些能力（不改变原版 OP 权限）。
- 原版 OP 与单机世界所有者始终被视为 `operator`。

## 名册展开规则

`RaceRoster` 把 `roster.json` 的 `groups` 展开为 `RaceGroup(name, members)`：

| 赛制 | 规则 |
|------|------|
| `SINGLE` | 每个组必须恰好一条路线，组名就是玩家名。 |
| `RELAY` | 至少两棒；`players` 省略时用 `<组名>-<棒次>` 作为游戏名；填写时长度必须与 `courses` 相同。 |
| `TEAM` | 必须恰好一条 `team` 路线；`players` 必须非空；每个成员都用这条路线。 |

共同校验：组名唯一且可作文件名、玩家不能重复登记、旁观者不能占队伍名额、路线必须存在。
名册在 `generate` 时固化进 round（`match.json` 的 `groups`），之后修改 `roster.json` 只影响新场次；
已有场次重启用存档里的名册。

## 组队成绩

`GroupResult` 在构造时收集本队每个成员的最新 `PlayerRun` 并分别判分。

### 接力

- 任意一棒结束即可出**临时成绩**（`published = grades.isNotEmpty()`）。
- 总用时 = 已结束各棒 `totalTenths` 之和；交棒等待时间不计入。
- 合格棒数 = `grades.count { it.qualified }`。
- 后续棒次出发前，要求所有更早的棒次都已“结束”（含漏点、DSQ），但不要求合格。

### 团队

- 只有**全员结束**后才发布（`published = allEnded`）。
- 团队用时 = 队员 `totalTenths` 的最大值。
- 每人各自按 `TEAM` 路线按序判分；全队打卡点号的并集必须覆盖 `partitionedcp`，缺一个就列在“缺少分点”里。
- `T` 需要：全员结束、人人合格、分点齐全。

## 存档格式与迁移

当前写出的 round 格式为 3：

```json
{
  "format": 3,
  "match": { /* RaceMatch */ },
  "groups": [ /* RosterGroup */ ]
}
```

`RaceStorage.load` 兼容：

| format | 差异 | 迁移方式 |
|--------|------|----------|
| 1 | 没有 `settings.json`；`roster` 是 `名字 → 路线` 映射；没有自定义摔落伤害 | `opened=true`、模式取 `match.worldmode`、`customFallDamage=false`；每个映射项变成单成员组 |
| 2 | 有 `settings.json`；`roster` 仍是映射 | 映射转成单成员组 |
| 3 | 当前格式 | 直接读取 |

选手文件兼容两种形态：老格式直接是一个 `PlayerRun`（含 `startTick`），新格式是
`{ "assignedCourse": ..., "run": ... }`。读取时会校验路线存在、玩家名合法、至少有一个字段非空。

`restoreGroupRunners()` 在载入组队场次时重建 `名字 → UUID` 索引，并断言“每条记录都有 run、
没有额外换线、玩家名与名册路线一致”，防止手改存档造成名额错乱。

## 测试锚点

| 测试类 | 锁定的行为 |
|--------|-----------|
| `ClassicRaceTest` | 错点可补正且保留在分段中、漏点不合格、连点合并、限时闭区间、时间格式 |
| `IndividualMeetTest` | 全点无序、积分与超时扣分、开赛/模式/清人、回溯与死亡记录、DSQ、传送失败回滚、格式 1/2 迁移、换线覆盖 |
| `GroupMeetTest` | 接力交棒与累计、DSQ 后仍可交棒、各棒独立赛制、团队最慢用时与分点覆盖、非法名册回滚 |
| `RaceStorageTest` | 重启续赛、两次独立生成、统计文件列、非法配置不替换当前场次、示例开启指北针 |
