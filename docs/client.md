# 客户端实现

`src/client` 负责三件事：把服务端下发的路线图变成可读、可操作的纸面；在 HUD 上显示时间与方向；
记录并导出选手轨迹。客户端不参与判分，所有比赛状态都来自 `NavigationState`。

## 模块关系

```
NavigationState ──► RaceHud ──► 显示计时/指北针/目标名称
                  └► RaceTrack ──► 轨迹日志 ──► PNG

course_map 物品 ──► CourseMapTextures ──► 纹理 + PaperView
                          │
                          ├► HeldCourseMaps ──► 第一人称纸面 / 物品图标
                          └► MapInspectionScreen ──► 光标拖动、缩放、旋转
```

`PaperView` 位于共享端 `map/`，同一张地图的旋转、缩放、平移状态在手持渲染、物品图标和读图界面之间共享。

## 入口

`OrienteeringModClient.onInitializeClient()`：

1. `CourseMapTextures.register()`：纹理请求、接收与缓存清理。
2. `RaceHud.register()`：导航包接收、HUD 元素、指北针偏好、轨迹采样。
3. `NavigationKeys.register()`：按键绑定与读图界面开关。

## 路线图纹理管线

### 缓存结构

`CourseMapTextures` 维护：

| 字段 | 内容 | 上限 |
|------|------|------|
| `textures` | 摘要 → 完整纹理（方形纸面，用于手持与界面） | 4 |
| `thumbnails` | 摘要 → 缩略纹理（最长边 128 px，用于物品图标、背包预览） | 64 |
| `views` | 摘要 → `PaperView`（旋转/缩放/平移状态） | 不淘汰 |
| `requested` | 摘要 → 最近请求时间（纳秒） | — |

两个纹理表都是 `LinkedHashMap(accessOrder = true)`，淘汰时跳过当前手持的摘要，优先移除最久未使用的一张。

### 请求时机

- 每个客户端 tick 检查主手与副手，缺少纹理就发 `MapRequest`。
- 打开任意容器界面时，每 2 秒最多补请求一张背包中尚未有缩略图的地图。
- 同一摘要 30 秒内不重复请求；断线时释放全部纹理并清空状态。

### 接收

`receiveImage` 只处理自己请求过的摘要，然后：

1. `CourseMaps.validatePng` 校验 PNG 头与尺寸；
2. 重新计算 SHA-256，必须与服务端摘要一致；
3. `NativeImage.read` 解码；
4. 建立 `PaperView(width, height)`（保留原始宽高比信息）；
5. `squareImage` 把非正方形图片居中放到正方形纸面上，底色 `0xfff6f0df`；
6. 生成最长边 128 px 的缩略图（缩略图缓存上限 64 张）与完整纹理；
7. 从 `requested` 移除。

失败只提示“路线图读取失败，请重新领取地图”，不会断开连接。

### 与原版地图的衔接

原版第一人称地图渲染只需要一个 `MapRenderState.texture`。`extract()` 把路线图纹理塞进该状态并清空装饰，
再由 Mixin 取消原版 `MapRenderer.render`，改画自定义纸面。

## 手持地图投影：`HeldCourseMaps`

### `ProjectedPaper`

每帧从当前矩阵链构造纸面平面：

```kotlin
clip = hudProjection × modelViewStack × pose.last().pose()
```

从 `clip` 的前三列构造 3×3 平面矩阵（并把近平面向前偏 0.01，避免纸面与手部模型 z-fighting），求逆后提供：

| 方法 | 作用 |
|------|------|
| `at(x, y, w, h)` | 屏幕像素 → 纸面坐标；射线在纸背后返回 `null` |
| `screen(point, w, h)` | 纸面坐标 → 屏幕像素 |
| `centerDistance(x, y, w, h)` | 光标到纸面中心的距离，用于命中测试排序 |

每帧开始时 `beginFrame()` 清空 `papers`，随后当读图界面打开时，把每个手持纸面的投影记录下来供界面使用。

### 单手持图适配 `fitOneHand`

主手持图且副手为空时，原版已经把地图放在屏幕中央，直接返回。其余情况（副手有物品、或双手各持一张）
需要把纸面收进半屏：

1. 计算纸面在屏幕上的水平跨度 `span`；
2. `scale = min(1, 0.44 * 窗口宽 / span)`；
3. 根据主手方向决定靠左还是靠右半屏，并把中心限制在对应半边内；
4. 通过 `PaperView` 反向求出目标纸面坐标，平移 + 缩放姿态矩阵，最后把 128×128 的纸面重新居中。

### 纸面渲染

`render()`：

- 读取摘要对应的纹理与 `PaperView`；
- 四个角 `(0,0)–(1,1)` 映射到 128×128 的局部坐标，UV 由 `view.textureAt()` 计算（自动应用旋转与缩放）；
- 用 `RenderTypes.text(texture)` 提交自定义几何，z 固定为 `-0.01`；
- 返回 `true` 让 Mixin 取消原版地图渲染。

### 物品图标

`icon()` 以当前 `PaperView` 的中心和 `0.5 / zoom` 半径，截取纹理的一块正方形区域，按 `turns` 旋转后画进
16×16 的物品格。这样背包里看到的就是选手当前放大的那一块纸面。

## 读图界面：`MapInspectionScreen`

按 H（默认）在第一人称且手持路线图时打开。特性：

- 透明、不暂停游戏（`isPauseScreen = false`、`isInGameUi = true`），背景完全不绘制。
- 顶部显示操作提示与各图当前倍率。
- 光标指向纸面时，左键拖动平移该图；滚轮以光标位置为锚点缩放（1–32 倍）。
- 光标在纸外时，滚轮让所有手持地图绕各自中心缩放。
- 命中测试：光标落在纸面矩形内的候选里，取离纸面中心最近的一张。
- 地图离开双手时界面自动关闭，关闭后保留旋转、缩放与位置。

按键绑定（`NavigationKeys`，分类“定向越野”）：

| 默认键 | 绑定 | 行为 |
|--------|------|------|
| H | `inspect` | 打开/关闭读图界面，或在界面内收回光标 |
| J | `rotate_left` | 两张图同时逆时针 90° |
| K | `rotate_right` | 两张图同时顺时针 90° |
| U | `compass_position` | 指北针在四个角之间切换 |
| I | `compass_visible` | 显示/隐藏指北针 |

## HUD：`RaceHud`

HUD 元素挂在准星之后（`HudElementRegistry.attachElementAfter(CROSSHAIR, …)`）。

### 状态

接收 `NavigationState` 时：

- 保存状态与当时的 `gameTime`，用于本地插值；
- `match` 为空表示没有在途记录 → 关闭轨迹；
- 否则切换到对应场次/出发的轨迹日志。

### 显示内容

| 内容 | 条件 | 位置 |
|------|------|------|
| 准星目标名称 | 指向起点/终点/检查点且未打开界面 | 屏幕中央下方 10 px |
| 检查点名称 | 指向已编号的检查点 | `检查点 <点号>` |
| 比赛用时 | `SCORE_CLOCK`（积分赛） | 顶部 5 px；读图界面打开时下移到 27 px 避开提示 |
| 指北针 | `COMPASS` 且用户未隐藏 | 四角可选，圆盘直径 64 个界面像素，边距 5 个界面像素。窄屏下的底角会避开快捷栏和副手槽 |

积分赛时钟是 `state.elapsedTicks + (当前 gameTime - syncTick)`，所以两次网络包之间也能平滑走秒。

### 指北针

- 圆盘正上方的三角标记表示面朝的方向。转动视角时，刻度和红白指针一起旋转，红端指向 `N`，白端指向 `S`。四个方位字母 `N`、`E`、`S`、`W` 始终正立。
- 位置偏好保存在客户端 `config/orienteering-client.cfg`：

```properties
compassPosition=BOTTOM_RIGHT
compassVisible=true
```

- U/I 键修改后通过 `writeAtomically` 立即写盘；文件损坏或缺失时使用右下角、显示。

![经典短程赛实机截图，左手持路线图，右下角的圆盘标出四个方位](images/compass-hud.webp)

## 轨迹：`RaceTrack`

### 日志格式

路径：

```
config/orienteering/<roundId>/<playerUUID>/<attemptId>.bin
```

每个采样点 16 字节：两个 `double`（X、Z），大端。日志只追加，不写时间戳；采样节奏由 tick 决定。

- 每 10 tick 最多写一个点，重复调用由 `lastTick` 去重。
- 打开文件时把长度截断到 16 的倍数，丢弃进程异常退出造成的半个点。
- 写失败后本次登录不再尝试，避免刷屏。
- 仅在有在途记录且未死亡时采样；冲线、死亡、断线时关闭流。

### 导出

主站查询后服务端发送 `EXPORT` 标志，`select()` 调用 `export()`：

1. 在单线程守护线程池中读取日志（不阻塞渲染线程）；
2. 计算坐标包围盒，留 5 格边距，最长边缩放到最多 2048 px；
3. 生成透明底 PNG，按移动速度着色：`speed = 2 * hypot(dx, dz)`（约等于格/秒），
   限制在 0–12 后映射到色相，速度为 0 时接近红色，快速移动偏蓝紫；
4. 写入 `<客户端游戏目录>/.orienteering/<比赛名>_track.png`；
5. 回到客户端线程提示成功、无数据或失败（仅当连接未切换）。

同一场比赛的下一次导出会覆盖同名 PNG。

## Mixin 细节

| Mixin | 注入点 | 目的 |
|-------|--------|------|
| `CourseMapPoseMixin` | `submitHandsWithItems` HEAD | 每帧清空 `ProjectedPaper` 缓存 |
| | `renderMap` 的 `submitCustomGeometry` 调用前 | 单手/副手持物时缩放并靠边 |
| | `renderMap` 的 `MapRenderer.render` 调用处（可取消） | 用路线图纸面替换原版地图 |
| | `submitArmWithItem` 中 `ItemStack.has(DataComponentType)` | 让路线图被当作“持有地图”，使用双手持图姿势 |
| `CourseMapStateMixin` | `extractMapRenderState` HEAD（可取消） | 把路线图纹理写进原版渲染状态 |
| `CourseMapIconMixin` | `GuiGraphicsExtractor.item(...)` HEAD（可取消） | 用 `HeldCourseMaps.icon` 画物品图标 |
| `HandProjectionAccessor` | `GameRenderer.hudProjection` | 读取 HUD 投影矩阵做纸面换算 |

所有注入点都在 `src/client/resources/orienteeringmod.client.mixins.json` 中声明。

## 客户端线程与资源

- 纹理注册、界面、HUD 全部在客户端主线程执行。
- 轨迹导出在后台线程读取与编码，完成后 `client.execute {}` 回到主线程提示。
- 断线时释放纹理（`textureManager.release`），但保留磁盘上的轨迹日志，方便重连后继续同一次出发。
