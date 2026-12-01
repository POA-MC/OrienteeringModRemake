# 文件与数据格式

本文件汇总运行期会读写的所有文件与 JSON 字段，便于手写配置、排查存档问题或编写外部工具。
所有路径中的 `.orienteering` 都位于**服务端**游戏目录；客户端自己的轨迹与配置在别处，见文末。

## 目录布局

```
<服务端游戏目录>/
├── config/
│   └── orienteering.cfg                 # 服务端开关（forceFoodLevel）
└── .orienteering/                       # 所有赛事数据的根目录
    ├── <比赛名>/                         # 一场比赛（可整体复制迁移）
    │   ├── matchseed.json               # 赛事种子（手工维护）
    │   ├── roster.json                  # 名册（可选，启用 useplayerroster 时必需）
    │   ├── maps/                        # 路线图原图（PNG/JPG/JPEG）
    │   ├── current-round                # 当前场次 UUID（纯文本，无换行）
    │   ├── rounds/<roundUUID>/
    │   │   ├── match.json               # 本场次固化的赛事与名册快照
    │   │   ├── settings.json            # 模式与开赛状态
    │   │   └── players/<playerUUID>.json
    │   ├── 0_stat.txt                   # /ORT stat 总表
    │   └── 1_statdetail.txt             # /ORT stat 明细
    ├── <比赛名>_<玩家名>.txt              # 主站成绩单（个人/接力按查询者）
    ├── <比赛名>_<玩家名>_teammatch.txt    # 团队赛成绩单
    └── .map-images/<sha256>.png         # 路线图缓存
```

`<比赛名>` 会经过 `requireFileName` 校验：不能为空、不能是 `.` / `..`、不能含控制字符或 `/`、`\`。

## `matchseed.json`

版本必须为 4。顶层字段：

| 键 | 类型 | 默认 | 说明 |
|----|------|------|------|
| `version` | int | 必填 | 固定 `4` |
| `matchname` | string | 必填 | 比赛名；成绩单与统计以它为前缀（比赛目录名由 `generate` 参数决定，通常相同） |
| `matchtype` | `single` / `relay` / `team` | 必填 | 赛制；后两者必须启用名册 |
| `defaultcourse` | string | 必填 | 默认路线名，必须存在于 `courses` |
| `courses` | array | 必填 | 路线列表，名称不能重复 |
| `spawn` | `[x, y, z]` | 必填 | 赛事中心坐标（回中心、死亡兜底） |
| `worldmode` | `training` / `match` / `admin` | `training` | 初始模式 |
| `useplayerroster` | bool | `false` | 是否启用 `roster.json` |
| `announcestart` | bool | `false` | `true` 时开局关闭出发，需 `/ORT openMatch` |
| `deathpolicy` | `penalty` / `abort` | `penalty` | 死亡罚时或取消资格 |
| `deathpenalty` | int | `0` | 每次死亡罚时（分钟） |
| `backpenalty` | int | `5` | 每次 `/ORT back` 罚时（分钟） |
| `spawnradius` | int | `0` | 死亡后寻找重生点的半径 |
| `nightvision` | bool | `false` | 在途是否给夜视 |
| `customfalldamage` | bool | `true` | 是否启用自定义摔落伤害 |
| `admin` | string[] | `[]` | 赛事管理员游戏名（区分大小写） |
| `spectator` | string[] | `[]` | 旁观者游戏名，不能与管理员重叠 |
| `drawcompass` | bool | `false` | 是否向客户端下发指北针标志 |

### 路线对象

| 键 | 类型 | 默认 | 说明 |
|----|------|------|------|
| `name` | string | 必填 | 路线名；同时决定领取哪些图片 |
| `cplist` | int[] | 必填 | 点号序列，0–999 |
| `validtime` | int | 必填 | 限时分钟数，0 表示不限 |
| `coursetype` | `classic` / `fullpoint` / `score` / `team` | `classic` | 判分方式 |
| `start` | `[x, y, z]` | `[0,0,0]` | 起点坐标 |
| `needteleport` | bool | `false` | 出发时是否强制传送到 `start` |
| `welcome` | string | `null` | 出发时附加的欢迎语 |
| `defaultscoresetting` | bool | `true` | 积分赛：是否按点号整除 10 计分 |
| `scorelist` | int[] | `[]` | 积分赛点值；`defaultscoresetting=false` 时长度必须等于 `cplist` |
| `overtimepermit` | int | `0` | 积分赛允许超时的分钟数 |
| `overtimepenalty` | int | `0` | 积分赛每超时一分钟扣的分 |
| `partitionedcp` | int[] | `null` | 团队赛分点；`coursetype=team` 时必填，可为 `[]` |

> Kotlin 属性与 JSON 键不同名的地方都用了 `@SerialName`（如 `cplist`、`validtime`、`partitionedcp`），
> 重命名代码属性时请保留这些键。

## `roster.json`

```json
{
  "groups": [
    { "name": "Pine", "players": ["Alice", "Bob"], "courses": ["first", "second"] }
  ]
}
```

| 字段 | 说明 |
|------|------|
| `name` | 组名/队名；个人赛时就是玩家名 |
| `courses` | 路线名列表，必须存在于 `courses` |
| `players` | 可选。接力赛按棒次对应 `courses`，长度必须一致；团队赛必填且全员共用一条路线 |

各赛制展开规则：

- **个人赛**：每组恰好一条路线，`players` 不使用，`name` 是游戏名。
- **接力赛**：至少两棒；省略 `players` 时游戏名为 `<组名>-1`、`<组名>-2`……
- **团队赛**：`courses` 必须是单条 `team` 路线，`players` 非空。

同一玩家不能出现在两个组；旁观者不能占队伍名额。名册在生成场次时写入 `rounds/<id>/match.json`，
之后修改 `roster.json` 只影响新生成的场次。

## 场次存档

### `rounds/<uuid>/match.json`

当前格式：

```json
{
  "format": 3,
  "match": { "...": "完整的 RaceMatch" },
  "groups": [ { "name": "Pine", "courses": ["together"], "players": ["Alice", "Bob"] } ]
}
```

旧格式兼容：

| format | `roster` 字段 | `settings.json` | 迁移 |
|--------|---------------|-----------------|------|
| 1 | `{"玩家名":"路线"}` | 可能缺失 | 视为 `opened=true`，`customFallDamage=false`，映射转为单成员组 |
| 2 | `{"玩家名":"路线"}` | 有 | 映射转为单成员组 |
| 3 | 无（用 `groups`） | 有 | 直读 |

### `rounds/<uuid>/settings.json`

```json
{ "mode": "training", "opened": true }
```

- `mode`：`training` / `match` / `admin`。
- `opened`：起点是否开放；`announcestart=false` 的场次固定为 `true`。

### `rounds/<uuid>/players/<playerUUID>.json`

新格式：

```json
{
  "assignedCourse": "points",
  "run": {
    "playerName": "Alice",
    "courseName": "points",
    "startTick": 1200,
    "startPosition": { "x": 2.5, "y": 65.0, "z": 0.5, "dimension": "minecraft:overworld" },
    "punches": [
      { "code": 31, "tick": 1320, "position": { "x": 10.5, "y": 65.0, "z": 0.5, "dimension": "minecraft:overworld" } }
    ],
    "finishTick": null,
    "deaths": 1,
    "backs": [
      {
        "tick": 1400,
        "label": "CP 31",
        "destination": { "x": 10.5, "y": 65.0, "z": 0.5, "dimension": "minecraft:overworld" },
        "from": { "x": 20.5, "y": 65.0, "z": 8.5, "dimension": "minecraft:overworld" }
      }
    ],
    "aborted": false,
    "pendingRespawn": null,
    "deathRecords": [
      { "tick": 1380, "position": { "...": "..." }, "cause": "DEATH" }
    ],
    "attemptId": "550e8400-e29b-41d4-a716-446655440000"
  }
}
```

说明：

- `assignedCourse` 是为**下一次出发**选择的路线；`run` 是当前/最近一次出发的事实。
- 旧存档的玩家文件直接就是 `run` 对象（含 `startTick`），读取时自动识别。
- `pendingRespawn` 表示死亡后尚未完成传送，重启后会继续把玩家送回该点。
- `attemptId` 用于客户端轨迹文件命名；旧存档没有时用 `round + uuid + startTick` 派生。
- 枚举值：`cause` 为 `DEATH` / `STUCK`（未加 `@SerialName`）；`mode` 等使用小写序列名。

## 统计文件

### `0_stat.txt`

个人赛每行 9 列，积分赛第 10 列：

| # | 列 | 示例 |
|---|----|------|
| 1 | 比赛名 | `spring` |
| 2 | 路线类型 `column` | `Classic` / `Full point` / `Score` / `Team` |
| 3 | 路线名 | `short` |
| 4 | 玩家名 | `Alice` |
| 5 | 原始用时 | `00:00:04.0` |
| 6 | 死亡次数 | `0` |
| 7 | 回溯次数 | `0` |
| 8 | 罚时后总用时 | `00:00:04.0` |
| 9 | 合格标记 | `T` / `F` |
| 10 | 积分（仅积分赛） | `11` 或负数 |

组队赛每队一行 3 列：

| # | 列 | 接力 | 团队 |
|---|----|------|------|
| 1 | 队名 | `Pine` | `Pine` |
| 2 | 状态 | 合格棒数，如 `2` | `T` / `F` |
| 3 | 用时 | 已结束各棒之和 | 最慢队员用时 |

### `1_statdetail.txt`

- 个人赛：每个已结束的选手一行分段，列顺序为
  `比赛名 \t 路线名 \t 玩家名 \t 点号 \t 用时 \t 点号 \t 用时 … \t`（行尾保留制表符）。
- 组队赛：不写分段行，只在文件末尾保留回溯记录（各棒/各队员的分段见主站成绩单）。
- 终点段点号写 `EN`。
- 文件末尾：

```
# Back records
# match	player	course	index	match_time	target	target_x	target_y	target_z	from_x	from_y	from_z
spring	Alice	short	1	00:01:00.0	CP 31	10.5	65.0	0.5	20.5	65.0	8.5
```

回溯记录覆盖所有选手，包括仍在途、尚未产生总表行的人。

## 成绩单

路径 `.orienteering/<比赛名>_<玩家名>[_teammatch].txt`。

- 首行比赛名，第二行状态摘要。
- 个人赛：状态行、罚时行（有死亡/回溯时）、积分行（如有）、逐段 `点号 \t 用时 \t ✓/×`、回溯明细；发送给聊天栏时改用 ` · ` 与人类可读回溯格式，不含 `\t`。
- 接力/团队：队伍状态、每棒/每队员；聊天栏只显示查询者自己的分段（不含 `\t`），文件包含全队。
- 团队分点缺失时状态行含“缺少分点 42”。

## `cartography.json`

放在 `.orienteering/<世界显示名>/` 下，仅 `/ORT sketch` 使用。

| 键 | 类型 | 默认 | 说明 |
|----|------|------|------|
| `regionNW` | `[x, z]` | 必填 | 西北角世界坐标（含） |
| `regionSE` | `[x, z]` | 必填 | 东南角世界坐标（含） |
| `maxairgap` | int | 必填 | 地面扫描允许跨越的可穿透格数，必须 > 0 |
| `ground` | `MaterialColor[]` | 必填 | 地面配色规则 |
| `foliage` | `MaterialColor[]` | `[]` | 树冠/植被配色规则 |
| `penetrate` | string[] | `[]` | 额外的可穿透方块（空气自动计入） |
| `emph` | string[] | `[]` | 强调方块：地面扫描遇到即采用其颜色 |
| `displaygap` | string[] | `[]` | 按间隙深度调色的材质 |
| `decrease` | int | `0` | 间隙每深一格减去的 RGB 值 |

`MaterialColor`：

```json
{ "material": "minecraft:stone", "R": 160, "G": 160, "B": 160 }
```

`material` 支持标签（`#minecraft:leaves`）、现代方块名和旧版别名。RGB 字段大写，分量 0–255。

## 客户端文件

| 路径 | 内容 |
|------|------|
| `config/orienteering-client.cfg` | 指北针偏好：`compassPosition`（`TOP_RIGHT`/`TOP_LEFT`/`BOTTOM_LEFT`/`BOTTOM_RIGHT`）、`compassVisible` |
| `config/orienteering/<roundId>/<playerUUID>/<attemptId>.bin` | 轨迹日志，每点 16 字节（X、Z 两个 double，大端），仅追加 |
| `<客户端游戏目录>/.orienteering/<比赛名>_track.png` | 导出的轨迹图，透明底、上方为北 |

服务端另有两类派生数据：

| 路径 | 内容 |
|------|------|
| `.orienteering/.map-images/<sha256>.png` | 已校验的路线图 PNG，按摘要缓存 |
| `.orienteering/<比赛名>/rounds/` | 所有历史场次，删除即失去旧成绩 |
