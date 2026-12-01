# 服务端玩法实现

本文件对应 `game/` 包，说明功能方块、命令、环境规则、导航同步、地图分发与工具物品。所有代码运行在服务端主线程
（Fabric 事件回调），渲染相关逻辑不在这里。

## 功能方块与站点

`Stations.kt` 注册五种方块及对应物品，全部放进创造模式“功能方块”标签页：

| 枚举         | 注册名                          | 作用                            |
|--------------|---------------------------------|---------------------------------|
| `START`      | `orienteeringmod:start`         | 起点，右键开始计时              |
| `CHECKPOINT` | `orienteeringmod:checkpoint`    | 检查点，带 BlockEntity 保存点号 |
| `FINISH`     | `orienteeringmod:finish`        | 终点，右键结束并传回赛事中心    |
| `RESULTS`    | `orienteeringmod:main_station`  | 成绩主站，右键生成/查看成绩单   |
| `MAPS`       | `orienteeringmod:map_dispenser` | 地图领取台，按当前路线发放地图  |

- 起终点与检查点使用 2×2×16 的立柱碰撞箱（`MARKER_SHAPE`），主站和领取台保持完整方块形状。
- 右键统一走 `StationBlock.useWithoutItem` → `RaceServer.use(kind, player, pos)`，返回 `SUCCESS` 以阻止后续交互。
- 检查点方块放置时（`setPlacedBy`）会立刻弹出编号对话框。未编号的检查点右键也会重新打开对话框；
  已编号的检查点右键则正常打卡。

### 检查点编号

`CheckpointEntity`：

- `code = -1` 表示未编号。
- `assign(value)` 只允许赋值一次，范围 0–999，写入 NBT 后 `sendBlockUpdated` 同步给客户端。
- `getUpdateTag` / `getUpdatePacket` 让客户端能读到点号，用于 HUD 显示。

`CheckpointEditor` 通过原版 `ConfirmationDialog` + 文本输入实现编号界面，确认按钮执行命令模板：

```
/ORT setPoint <x> <y> <z> $(code)
```

权限：`canEdit` 要求是当前场次的组织者（无场次时退化为 `mayBuild()`）、不是旁观者、且 `mayInteract`。
`assign` 还会检查与方块的距离（`isWithinBlockInteractionRange`），防止远程改点。

## 站点交互流程

`RaceServer.useRaceStation` 是唯一的业务分发点：

| 站点         | 行为                                                                                       |
|--------------|--------------------------------------------------------------------------------------------|
| `START`      | `RaceSession.start()`，随后发送导航状态，聊天栏输出“出发！路线 …”、队伍标签与 `welcome`。  |
| `CHECKPOINT` | 读取 `code`，`RaceSession.punch()`，返回“打卡 31”。                                        |
| `FINISH`     | `RaceSession.finish()`，把玩家传回赛事中心，重发导航，提示去主站。                         |
| `RESULTS`    | `RaceSession.gradeStrip()` 写成绩单，`RaceNavigation.send(export=true)` 让客户端导出轨迹。 |
| `MAPS`       | 按 `courseFor()` 解析当前路线并调用 `CourseMaps.give()`。                                  |

`RaceServer.guarded {}` 负责把 `IllegalArgumentException`（业务错误，中文消息）和 `IOException`（读写失败）
转换成聊天栏提示；成功返回 1，失败返回 0。

### 玩家扩展函数

| 函数                                   | 说明                              |
|----------------------------------------|-----------------------------------|
| `ServerPlayer.tell(text)`              | 发送纯文本系统消息。              |
| `ServerPlayer.isOperator()`            | 原版 OP 或单机世界所有者。        |
| `ServerPlayer.raceTick()`              | 主世界 `gameTime`，全场统一时钟。 |
| `ServerPlayer.racePosition()`          | 当前坐标 + 维度 ID。              |
| `ServerPlayer.raceCenter(race)`        | 赛事中心（`match.spawn`）。       |
| `ServerPlayer.moveToRacePosition(pos)` | 跨维度传送并清除摔落距离。        |

## 命令：`/ORT` 与 `/ort`

`RaceCommands.register` 注册大写 `/ORT`，并把 `/ort` 重定向到同一棵树。所有命令通过 `withFeedback {}` 包装：
成功发 `sendSuccess`，异常发 `sendFailure`，不会把堆栈打到日志。

### 命令一览

| 命令                               | 权限               | 说明                                                                                                                          |
|------------------------------------|--------------------|-------------------------------------------------------------------------------------------------------------------------------|
| `/ORT generate [比赛目录]`         | 组织者             | 读取 `matchseed.json`（启用名册时再读 `roster.json`）生成新场次。省略目录名时使用 `worldData.levelName`（单机即世界显示名）。 |
| `/ORT loadMatch [比赛目录]`        | 组织者             | 从 `current-round` 恢复场次。                                                                                                 |
| `/ORT openMatch`                   | 组织者             | 开放出发；仅 `announcestart=true` 的场次可用。                                                                                |
| `/ORT closeMatch`                  | 组织者             | 关闭出发；已在途的选手不受影响。                                                                                              |
| `/ORT changeMode`                  | 组织者             | 训练 → 正式 → 管理循环，并刷新所有在线玩家角色。                                                                              |
| `/ORT clearPlayers`                | 组织者             | 归档当前 round 并新建，保留路线分配、模式与开赛状态。                                                                         |
| `/ORT stat`                        | 无显式限制         | 导出 `0_stat.txt` 与 `1_statdetail.txt`（建议只由组织者执行）。                                                               |
| `/ORT getCourse`                   | 玩家               | 显示自己的路线与队伍/棒次。                                                                                                   |
| `/ORT changeCourse <路线>`         | 玩家               | 按赛制与模式限制自行换线。                                                                                                    |
| `/ORT setCourse <玩家> <路线>`     | 组织者             | 为在线玩家换线并重新发图。                                                                                                    |
| `/ORT home`                        | 玩家               | 回赛事中心；在途禁止使用。                                                                                                    |
| `/ORT back`                        | 玩家               | 回到最后打卡位置/起点/中心，按 `backpenalty` 罚时。                                                                           |
| `/ORT stuck`                       | 玩家               | 传送到附近地表；在途按一次死亡罚时，赛外免费。                                                                                |
| `/ORT setPoint <x> <y> <z> <点号>` | 玩家（需编号权限） | 检查点编号；主要供对话框调用。                                                                                                |
| `/ORT sketch`                      | 玩家 + 单机        | 开始制图，见 [cartography.md](cartography.md)。                                                                               |

补充：

- `generate` / `loadMatch` 的参数是 `greedyString`，补全列表来自 `.orienteering/` 下包含对应文件的子目录。
- `organizer(source)` 对命令来源做了区分：控制台始终通过；玩家必须直接执行（来源是玩家本人，而不是命令方块等），
  再结合 `RaceSession.organizer()` 判断。
- `stat` 没有 `requires`，它只要求存在当前场次，因此任何能执行命令的人都能导出；若要收紧权限，改这一处即可。

## 环境规则：`RaceEnvironment`

在 `SERVER_STARTED` 读取 `config/orienteering.cfg`，文件不存在时创建并写入默认值：

```properties
forceFoodLevel=false
```

每 tick（`END_SERVER_TICK`）对每个在线玩家调用 `updatePlayer`：

- `forceFoodLevel=true` 时，在途玩家饥饿值固定 15，其余 20。
- 每 20 tick 刷新一次角色与夜视，避免每 tick 重复设置游戏模式。

### 角色

`applyRole`：

1. 连接尚不能接收消息时跳过。
2. 无活动场次时直接返回。
3. 名册外的玩家在专用服务器上会被断开；单机不踢人，继续执行后续模式设置。
4. 旁观者强制 `SPECTATOR`。
5. 非组织者强制 `ADVENTURE`（组织者保留自己的模式）。

玩家加入、模式切换、场次载入时都会重新执行。

### 夜视

只管理自己添加的隐藏效果（环境效果、不可见、等级 0、剩余 310 tick）。玩家自带的夜视药水不会被删除；
仅当“是我们添加的实例且剩余 < 250 tick”时才续期。

### 死亡与重生

- `ALLOW_DAMAGE`：仅对玩家摔落伤害生效，且 `customfalldamage=true`。
    - 原始伤害超过最大生命值一半 → 改为 100 点虚空伤害（必死）。
    - 否则 → 只受一半伤害。
    - 原版摔落伤害被取消，避免重复结算。
- `AFTER_DEATH`：仅处理在途玩家。
    - `deathpolicy=abort`：重生点设为赛事中心，记录 `pendingRespawn` 并取消资格。
    - `deathpolicy=penalty`：在死亡点附近 `spawnradius` 内找可站立地表，找不到则回中心。
    - 调用 `RaceSession.died()`，重发导航，提示罚时或 DSQ。
- `AFTER_RESPAWN`：若存在 `pendingRespawn`，传送过去并清除。

`surfaceNear` 的搜索：半径 0 时只试脚下 1 次，否则随机 32 次；检查世界边界、区块已加载、高度图
`MOTION_BLOCKING_NO_LEAVES`、脚下实心、脚部与头部两格空气。

## 导航同步：`RaceNavigation`

`NavigationState` 是唯一的服务端 → 客户端状态包：

```kotlin
match, round, attempt, flags, elapsedTicks
```

| flag              | 含义                                     |
|-------------------|------------------------------------------|
| `RUNNING = 1`     | 有在途记录（`finishTick == null`）       |
| `COMPASS = 2`     | 赛事开启 `drawcompass`，客户端显示指北针 |
| `SCORE_CLOCK = 4` | 积分赛，客户端显示比赛用时               |
| `EXPORT = 8`      | 已冲线且本次是主站查询，客户端导出轨迹   |

发送时机：

- 玩家加入时；
- 每 20 tick 发送给所有在途玩家；
- 出发、冲线、死亡、换线、主站查询等关键事件后。

`elapsedTicks` 已经包含罚时：`(结束或当前 - 开始) + (死亡数 × deathMinutes + 回溯数 × backPenalty) × 1200`。
客户端只做本地插值，不自行计算罚时。`attempt` 优先用 `PlayerRun.attemptId`；旧存档缺失时用
`nameUUIDFromBytes(round:player:startTick)` 生成稳定值，保证轨迹文件连续。

## 路线图分发：`CourseMaps`

### 物品与网络包

- 物品 `orienteeringmod:course_map`（`stacksTo(1)`），通过数据组件 `orienteeringmod:map_image` 保存 SHA-256 摘要。
- `MapRequest(digest)`：客户端请求纹理。
- `MapImage(digest, bytes)`：服务端返回 PNG 原始字节。

### 服务端安全校验

收到 `MapRequest` 时：

1. 摘要必须是 64 位小写十六进制。
2. 玩家背包里必须确实有持有该摘要的路线图（防止越权读取任意缓存文件）。
3. 同一玩家同一摘要 20 tick 内重复请求会被忽略。
4. 只从 `.orienteering/.map-images/<digest>.png` 读取，并校验大小与 PNG 头。

### 领取地图

`CourseMaps.give(race, player, course)`：

1. 先清空玩家身上所有旧路线图。
2. 要求 `<比赛目录>/maps/` 存在。
3. 选取文件名（不含扩展名）以路线名开头（忽略大小写）的 `png/jpg/jpeg` 文件；
   与路线名完全相同的图片优先，其余按文件名排序。
4. 逐个转换：PNG 直接校验并读取，JPEG 用 ImageIO 解码后重新编码为 PNG（每边上限 4096，文件上限 64 MiB）。
5. 计算摘要并缓存到 `.orienteering/.map-images/`，构建物品。
6. 放入背包（背包满时掉落在身边），返回“已领取地图 …”以及被跳过的文件及原因。
7. 没有任何可用图片时报错，并列出跳过原因。

`validatePng` 只读文件头：签名、IHDR、宽高范围，不解码像素，避免恶意图片消耗内存。

## 工具物品：`RaceTools`

### 赛事铲 `orienteeringmod:race_shovel`

- 钻石铲属性，耐久 65536。
- 只有**在途选手**能清障；目标不能是空气，也不能是任何赛事站点。
- 冷却 2400 tick（正常速度 2 分钟），通过 attachment `orienteeringmod:shovel_ready_at` 持久化并 `copyOnDeath`，
  换铲、换维度、重新登录都会保留剩余时间。
- 清除方块时使用 `UPDATE_SUPPRESS_DROPS`，方块与容器内容都不掉落。
- 客户端同时注册了 `UseBlockCallback`：命中可清除方块时返回 `SUCCESS`，避免客户端预测出“幽灵方块”。
- `restoreCooldown` 在加入与重生时把剩余 tick 重新加到原版物品冷却上。

### 日出时钟 `orienteeringmod:sunrise_clock`

右键把主世界时间设为当天第 23250 tick（日出前），保留天数与比赛计时：

```kotlin
dayStart + 23250   // dayStart = floorDiv(overworldClockTime, 24000) * 24000
```

两个物品都注册进创造模式“工具与实用物品”标签页。

## 日志

| Logger 名                     | 用途                         |
|-------------------------------|------------------------------|
| `orienteeringmod`             | 服务端通用错误、配置读取失败 |
| `orienteeringmod.maps`        | 路线图读取/编码失败          |
| `orienteeringmod.cartography` | 制图任务失败                 |
| `orienteeringmod.hud`         | 客户端指北针设置读写         |
| `orienteeringmod.track`       | 客户端轨迹写入/导出          |
