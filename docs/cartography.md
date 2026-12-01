# 制图实现

`cartography/` 提供 `/ORT sketch`：在单机世界把指定区域的地形扫描成四份底图文件。它不是比赛运行时的一部分，
而是给组织者制作路线图素材的离线工具。

## 使用前提

`TerrainSketch.start` 会依次检查：

1. 玩家在**单机世界**，且没有开放局域网（`server.isSingleplayer && !server.isPublished`）；
2. 当前没有已加载的赛事（`RaceServer.active == null`）；
3. 没有正在运行的制图任务；
4. `.orienteering/<世界显示名>/cartography.json` 存在且可解析。

配置中的区块可以未加载——读取走区域文件，不会生成新区块；但**必须已经生成过**，否则报“区块尚未生成，请先探索该区域”。
加载赛事或退出世界会在下一次 tick 取消任务，之前成功导出的文件保持不变。

## 配置

见 [file-formats.md](file-formats.md#cartographyjson)。解析后的模型：

| 类型 | 说明 |
|------|------|
| `SketchConfig` | 原始配置：两个角、最大穿透间隙、四种材质规则列表。 |
| `SketchRegion` | 对齐后的区块范围：`west/north/east/south`（区块坐标）与 `width/depth`（方块数）。 |
| `MaterialColor` | 一条“材质 → RGB”规则；`argb()` 校验分量并补上 alpha。 |
| `TerrainMaterial` | 每个方块的预计算结果：地面色、树冠色、是否可穿透、是否植被、是否强调、是否按间隙调色。 |

`SketchConfig.region()`：

- `maxairgap` 必须大于 0；
- 两个角都必须是 `[X, Z]`，按西北、东南顺序，且在世界坐标范围内；
- 坐标右移 4 位对齐到区块（对负数等价于向下取整）。两端都包含，并向外扩展到完整区块。

`SketchRegion.cells()` 做内存预检：`宽 × 深` 必须能放进 `Int`，且 `格子数 × 32` 不超过最大堆的一半
（三张采样数组 + 图像 + 编码缓冲），否则在分配前就报错。

## 方块材质解析：`BlockPalette`

初始化时遍历整个方块注册表，为每个方块生成 `TerrainMaterial`：

```
permeable  = 方块默认状态是空气 || 在 penetrate 列表中
vegetation = 出现在 foliage 配色规则中 || 属于 leaves/log/tallgrass/double_plant/vine
ground     = 命中的 ground 颜色，未命中为 0（透明）
canopy     = 命中的 foliage 颜色，未命中为 0
emphasized = 在 emph 列表中
shadeGap   = 在 displaygap 列表中
```

材质选择器支持三种写法：

1. **标签**：`#minecraft:leaves`，通过 `TagKey` 展开为方块集合。
2. **现代方块名**：`minecraft:short_grass`。
3. **旧版别名**：如 `grass`、`leaves2`、`log`、`tallgrass`、`flowing_water`、`wool`、`snow_layer` 等，
   由 `legacyNames` 展开为现代名称或标签。

同名规则按优先级覆盖（数字越大越后应用）：

| 优先级 | 来源 |
|--------|------|
| 0 | 标签、以及旧别名展开后仍是标签的项 |
| 1 | 旧别名展开出的具体方块 |
| 2 | 直接写的具体方块名 |

因此 `{"material":"minecraft:leaves", …}` 可以覆盖 `#minecraft:leaves` 的默认配色。

## 扫描流水线

```
/ORT sketch
  └─ TerrainSketch.start
       ├─ 读 cartography.json → SketchConfig
       ├─ region() → SketchRegion（区块范围）
       ├─ BlockPalette（方块 → 材质）
       └─ TerrainSurvey（三张与区域等长的数组）
            └─ SurveyJob
                 ├─ SketchChunks.read(chunkPos)  每 tick 读一个区块
                 ├─ Columns.sample(...)          每 tick 最多 256 列 / 3 ms
                 ├─ 所有区块采完 → 后台 SketchExport.prepare
                 └─ 完成后 publish() → 四个文件落地
```

### 区块读取：`SketchChunks`

- 先用 `getChunkNow` 取已加载区块，直接复用其 `LevelChunkSection`。
- 未加载时用 `chunkMap.read(pos)` 读区域文件，再经 `upgradeChunkTag`、`SerializableChunkData.parse` 解码；
  **不申请 chunk ticket，也不触发生成**。
- 要求区块状态为 `FULL`，且存档坐标与请求一致。
- `Columns` 只保留首尾非空 section 之间的范围，避免每列都从世界底部扫到顶部。
- 采样时按 `(z << 4) + x` 的列号计算区域数组下标，坐标换算完全基于世界坐标。

### 逐列采样：`TerrainSurvey.sample`

每个方块列做两遍扫描。

**自上而下（植被图 + 高度）**

```
for y in top downTo bottom:
    material = materialAt(y)
    if material 可穿透: continue
    if 还没有表面: 记录表面
        foliage = canopy 颜色（为 0 时退回 ground 颜色）
    if material 不是植被:
        heights = y
        break
```

所以：

- 高程取“从上往下第一个非植被的实心方块”（树叶、原木、草等会被跳过）；
- 植被图取“从上往下第一个非可穿透方块”，优先使用 canopy 颜色。

**自下而上（地面图）**

```
last = null; gap = 0; lastGap = 0
for y in bottom..top:
    material = materialAt(y)
    if material 是强调块: return material.ground      // 如 log，立即作为地面
    if material 不可穿透:
        last = material
        if gap > 0: lastGap = gap
        gap = 0
        continue
    if last != null && ++gap >= maxairgap: break
return last?.groundColor(lastGap, decrease) ?: 0
```

含义：

- 从下往上找最近的地面，允许跨过最多 `maxairgap - 1` 格可穿透方块（例如树冠下的空气）；
  当连续间隙达到 `maxairgap` 格时停止上升，并返回间隙下方最近的地面色；
- `emph` 中的方块（典型是树干）一旦遇到就直接作为该列地面，用来表现陡坡或树下的地形；
- `displaygap` 中的材质会按跨过的间隙深度调色，每格减去 `decrease`，结果钳制在 0–255；
- 找不到任何地面时颜色为 0（透明），高程为 `NO_HEIGHT`，CSV 留空。

### 任务调度：`SurveyJob`

- 区块按 X 递增、再按 Z 递增的顺序扫描，每块 256 列。
- 每 tick 只处理一个区块；区块读取是异步的，未就绪时本 tick 直接返回。
- 已就绪的区块在 3 ms 预算内尽量多采列，避免卡顿。
- 全部采完后在后台线程调用 `SketchExport.prepare`，下一次 tick 检查是否完成并发布。
- `cancel()` 设置 `@Volatile cancelled`，导出过程会在每个文件/每行检查并抛 `CancellationException`。

## 输出文件

`SketchExport` 先在输出目录下创建 `.sketch-*` 临时目录，全部写完后再整体替换，避免留下半套文件。

| 文件 | 内容 |
|------|------|
| `ground.png` | 自下而上看地面：遇到 `emph` 直接取该方块；跨过连续 `maxairgap` 格可穿透方块后取间隙下方方块。 |
| `foliage.png` | 自上而下第一个可见方块，按树冠或地面配色；叠加棕色等高线（以 Y=0 为基准，每 5 格一条）。 |
| `ground-height.png` | 左侧是地形（1 格 1 像素，北朝上），按每 1 格高度配色；右侧图例列出高度与范围；灰色表示空列。 |
| `ground-height.csv` | 首行是世界 X，首列是世界 Z；值为最高有效地面的 Y，空列留空。 |

### 等高线

`TerrainImages.contours` 遍历每个 2×2 像素单元，取四个角的高度：

- 任一角为空列则跳过；
- 高度等级从 `(floorDiv(最小高度, 5) + 1) * 5` 开始，到最大高度，步长 5；
- 对每个等级，在四条边上线性插值求交点，成对连线；
- 四个交点的情况按平均高度调整顺序，正确处理鞍点。

### 高程图

- 有效高度范围决定调色板：HSB 色相从 0.62（低，蓝）到 0.04（高，红），饱和度 0.64，亮度 0.63→0.96。
- 自动避开与 `NO_DATA`（浅灰）相同的颜色，并保证每级颜色唯一。
- 图例每列 32 个色块，列宽 70 px；图例宽度至少 220 px。
- 图像尺寸有内存保护，超出时要求缩小扫描范围。

## 失败与回滚

| 情况 | 结果 |
|------|------|
| 区块未生成 | 报错并提示先探索该区块，任务取消 |
| 玩家离开世界 / 开放局域网 / 载入赛事 | 下一次 tick 取消任务 |
| 服务器停止 | `SERVER_STOPPING` 取消任务 |
| 导出期间被取消 | 抛 `CancellationException`，旧文件不动 |
| 输出路径被目录占用 | `publish()` 报错，旧文件保留 |
| 替换过程中 IO 失败 | 删除已安装的新文件、恢复 `.bak`，再抛出 |

`close()` 会删除临时目录中的残余文件与目录本身。

## 性能要点

- 每列只上下各扫一次，且方块 → `TerrainMaterial` 的查找是 `IdentityHashMap`，避免热路径上做字符串解析。
- 区块数据只保留非空 section 范围。
- 主线程每 tick 最多约 3 ms 用于采样，导出在后台线程完成。
- 区域大小在分配数组前校验，防止 `/ORT sketch` 直接 OOM。
