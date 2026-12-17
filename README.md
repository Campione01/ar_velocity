# AR Velocity

AR Velocity (`ar_velocity`) is a client-side mod for Minecraft 1.21.1 on NeoForge. It gives Iris shader packs a per-vertex motion vector, `at_velocity`, for moving entities, block entities, the items they carry and particles. It works with Accelerated Rendering's compute path and with supported draws that build their vertices on the CPU.

This is an unofficial community mod. It is not affiliated with or endorsed by the authors of Accelerated Rendering, Iris or Super Resolution. Please do not report problems with it to those projects.

## Why

Temporal upscalers and temporal anti-aliasing (DLSS, FSR, TAA) use earlier frames to build the current one. Camera motion tells the shader pack where a stationary surface was in the last frame. A moving model needs its own motion vectors too. Otherwise a moving edge can blur or leave a trail.

Accelerated Rendering transforms entity vertices on the GPU. AR Velocity computes their motion in the same pass. For a mesh built on the CPU it can instead follow the vertices from one draw to the next. The shader pack reads the same attribute in both cases.

## Supported Environment

- Minecraft 1.21.1, NeoForge 21.1.x, Java 21. Client only.
- Accelerated Rendering 1.0.14 or newer for Minecraft 1.21.1. The hooks were checked with `1.0.14-1.21.1-alpha`, `1.0.16-1.21.1-alpha` and `1.0.17-1.21.1-alpha`.
- Iris 1.8.x for NeoForge and OpenGL 4.6 for the Accelerated Rendering compute path.
- An Iris shader pack that uses `at_velocity` as a floating-point `vec3` at location 9 in the programs you want to cover. Particle programs need to read it too. A shader pack decides how to turn the attribute into motion vectors for the upscaler.

Super Resolution is optional. For packs that use its Iris extension, the older 0.9.2 setup uses `enable_iris_extension = true`. With the event API checked in 0.9.3-alpha.2+opengl, AR Velocity can supply `SR_IRIS_EXT_VELOCITY=1` when Super Resolution leaves the extension off at startup. AR Velocity never defines `SR_IRIS_EXT_ENABLED`. A pack that requires both macros still needs the other one.

ParticleStorm is optional. The `cpu-storm` mixin uses `@Pseudo` and only applies if the particle manager is present. Its CPU particles need a compatible draw using the game's particle format. A renderer with its own format and core shader, such as ThreeDimensionParticle, can bypass this path.

AsyncParticles GPU particles, including GPU particles from ParticleStorm, need another mod to provide `pack.asynccompat.api.MotionVectors` v1. With a particle reader in the current pipeline, AR Velocity checks the API methods and layout (four corners, 44 bytes per vertex, unknown ID 0) and calls `subscribe(1, listener)`. If the API is missing, incompatible or cannot accept the subscription, the log names `ap-gpu` in a warning. CPU particles and entity rendering can still use their own paths.

## Installation

1. Install NeoForge, Accelerated Rendering and Iris. Remove `at_velocity_port` if present. It supplies the same attribute and is incompatible with this mod.
2. Place `ar_velocity-0.1.11.jar` in the client's `mods` directory. The SHA-256 of the released jar is `492bec726d1cb6bb4edf76eb5ba86cd79eb8212b6b6b013b40c0536811d50d29`.
3. Start the game, select a shader pack that reads `at_velocity` and enter a world.

Look for these lines as programs and draws come into use.

```text
ar_velocity: active; at_velocity is vertex attribute 9, fed from a per-vertex buffer (shader storage binding 6) ...
ar_velocity: a program that reads at_velocity from attribute 9 is in use (first: ...)
ar_velocity: velocity buffer in use (12 bytes per vertex of the entity vertex buffer)
```

The first and last lines describe the compute path for entities. The middle one means a linked program uses the attribute. During a shader pack reload or a change of world, `ar_velocity: no program reads at_velocity any more` can appear before the next reader links.

When AR Velocity supplies the macro, it registers it for each eligible event. The first successful registration in each external shader pack load logs `ar_velocity: registered SR_IRIS_EXT_VELOCITY=1`. If Super Resolution supplies the macro itself, expect no such line from AR Velocity.

## Settings

There is no config file for the mod. These JVM arguments are optional.

- `-Darvelocity.disable=true` switches the mod off.
- `-Darvelocity.coverage=true` logs a summary at most once every ten seconds. In `cpu[...]` and `particles[...]`, `v=` is paired vertices over recorded vertices and `draws=` is draws with a pair over reader draws over all recorded draws. The particle count covers CPU meshes. A match against GPU history can arrive in a later summary. `ar[...]` counts inputs to Accelerated Rendering before culling. None of these counts measure visible pixels.

The old `-Darvelocity.anyArVersion=true` switch is ignored.

## Startup Check

AR Velocity checks the classes, methods, fields and instructions it needs and the SHA-256 of the two Accelerated Rendering shader sources it adapts. The jar lists the hooks in `META-INF/hooks/ar_velocity.json`. A source build also writes `out/HOOKS.md`.

Here is the startup line when all 104 static checks pass.

```text
ar_velocity: hook check: all 104 static hooks present; preflight eligible: attribute, frame, pipeline-readers, entity-readers, view-lifetime, particle-readers, ap-gpu, cpu-upload, cpu-entity, cpu-fishing-face, cpu-orb-face, cpu-dragon-face, cpu-items, cpu-parts, particle-layout, velocity, macro-log, coverage, entity-owner, block-entity-owner, decorated-renderers, item-stacks; awaiting postApply: cpu-particle; optional postApply: cpu-storm
```

`preflight eligible` means a part passed its initial checks. Other mods can still change the draw instructions. `awaiting postApply` means the mod has to find the actual particle call in the merged class. `optional postApply` applies only when the corresponding class exists. Look for the following lines when those classes load.

```text
ar_velocity: installed cpu-particle in net.minecraft.client.particle.ParticleEngine (postApply)
ar_velocity: installed cpu-storm in org.mesdag.particlestorm.particle.MolangParticleManager (postApply)
```

An installation line confirms the hook at that point. Check coverage to see whether vertices from a particular effect actually matched. With the optional GPU integration, `ar_velocity: subscribed to MotionVectors API v1` confirms the subscription. The first accepted color draws are logged separately as `first accepted AP ordinary color draw` and `first accepted AP Storm color draw`.

| Part | Needs | What it does |
|---|---|---|
| `attribute` | — | Requests location 9 before linking and identifies programs that read `at_velocity`. |
| `frame` | `attribute` | Follows the main view and keeps track of frame time. |
| `pipeline-readers` | `frame` | Checks the shaders of the current Iris pipeline. |
| `entity-readers` | `pipeline-readers` | Identifies entity and block entity programs. |
| `view-lifetime` | `pipeline-readers` | Releases CPU history, particle subscriptions and buffers on world unload or shutdown. |
| `particle-readers` | `view-lifetime` | Identifies the regular and translucent particle programs. |
| `ap-gpu` | `particle-readers` | Checks for the optional v1 API when a particle program reads the attribute. |
| `cpu-upload` | `view-lifetime` | Follows a mesh from its builder to the vertex buffer and the draw. |
| `cpu-entity` | `cpu-upload`, `entity-readers` | Matches faces in CPU-built Iris entity meshes. |
| `cpu-fishing-face`, `cpu-orb-face`, `cpu-dragon-face` | `cpu-entity` | Track the camera-facing quad of a fishing bobber, experience orb or dragon fireball independently. |
| `cpu-items`, `cpu-parts` | `cpu-entity` | Distinguish items, hands and model parts. |
| `particle-layout` | `cpu-upload`, `particle-readers` | Checks the game's particle format and render type. |
| `cpu-particle`, `cpu-storm` | `particle-layout` | Find the particle draw in the game and in ParticleStorm independently. |
| `velocity` | `entity-readers` | Computes and supplies motion vectors for Accelerated Rendering. |
| `macro-log`, `coverage` | `velocity` | Limit the macro message to one per external pack load and collect optional Accelerated Rendering counts, respectively. |
| `entity-owner`, `block-entity-owner` | `frame` | Identify the entity or block entity being drawn. |
| `decorated-renderers` | `velocity` | Finds the renderer inside a temporary wrapper for outlines, sprites or decals. |
| `item-stacks` | `block-entity-owner` | Tells items on a block entity apart by their stack. |

A warning of the form `[ar_velocity] hook unavailable: <part> -> <hook> (<reason>)` names the missing hook. Its part and any parts that need it stay off. The startup summary lists failures it already knows under `backed off`. A later warning can come from a merged class or an optional API. For instance, a missing `cpu-storm` draw leaves `cpu-particle` available.

The `macro` listener is installed separately during mod construction when the attribute and velocity hooks are available. A missing Super Resolution event API can produce a `macro` warning. Losing `macro-log` alone affects the message only.

## How It Works

The attribute carries the current view-space vertex position minus its position in the previous rendered frame in its own view space. An unmatched vertex gets zero. A valid pair has `1e-30` added to x so the shader pack can tell a stationary match from missing data.

- **Accelerated Rendering.** Each draw gets a second entry after its transform. The difference between its current and previous model-to-view matrices lets the transform and mesh upload compute shaders write 12 bytes per vertex to a separate buffer at shader storage binding 6. The buffer is attached to attribute 9 for the draw that uses it.
- **CPU meshes.** The mod records ranges of vertices as the game builds a mesh. For entities it uses the owner, part, layer, item and ordered texture coordinates to match faces. For particles it follows the four corners even when the sprite changes. Motion stays in vertex order when a draw sorts the indices. The mod restores the vertex array and the current attribute value after the draw.
- **AsyncParticles GPU quads.** With the optional API, a compute shader reads the expanded corners and keeps the previous positions on the GPU. A single quad can change between CPU and GPU drawing when both paths have the same nonzero birth ID, layer and corner order. Only the ranges of successful color draws enter the shared history. An extra depth draw does not count twice.

## What It Does Not Do

- It changes no vertex format. It loads its two entity compute programs alongside the original ones. With no shader pack or no reader for these vertices, Accelerated Rendering uses its own programs.
- It supplies a vertex attribute. The shader pack still has to select the motion for each pixel, including pixels where transparent surfaces overlap.
- It has no network access and writes no files.

## Measured Results

**Entity sharpness (0.1.3 and 0.1.4).** In the 0.1.3 test on one machine, under DLSS through Super Resolution 0.9.2 at ratio 3.0, a moving entity kept about 98 % of the sharpness it has when it stands still, against about 85 % without the motion vectors. Version 0.1.4 was compared with 0.1.3 in the same test scenes on that machine. The sharpness figures were the same within noise, and items of one kind that swap slots on a campfire no longer got a false motion vector for a frame.

**CPU particles (0.1.11).** On one Minecraft 1.21.1 client with Iris and AsyncParticles, the translucent CPU queue held 94 shriek particles. With coverage enabled, 96,064 of 99,280 recorded particle vertices matched the previous frame (96.8%). The unmatched vertices were first appearances. The recorded total was about 93% of the expected vertex count. The percentage applies to the recorded vertices only.

On the same machine, four runs of 0.1.11 and four of 0.1.7 gave increases of 0.027, 0.031 and 0.039 ms per frame in Super Resolution's GPU time across three comparisons. System load was 79–97%. Even repeated runs of 0.1.7 differed by more than the 1.5% tolerance for whole-frame CPU time, so the test could not resolve the CPU cost.

## Known Limitations

- The checks depend on internals of Iris and Accelerated Rendering. Look at the picture after updates. A hook found in a merged class can still be affected by a later transformation.
- The mod follows one level view per frame. Portals, mirrors, panoramas, the shadow pass, first-person hands and the blob shadow under an entity do not get their own motion vectors. If a mod makes the game's own level call twice, the first one is followed. If that call is absent, the first level render is followed. A change between these choices breaks history for a frame.
- A jump over eight blocks after correcting for camera movement, or a gap of more than a second between frames, breaks the match. A short teleport can still look like continuous motion.
- The CPU entity path expects the 56-byte Iris entity layout. It can drop matches when identical faces swap order or a large rotation looks like a swap. A later batch cannot undo a draw already submitted. A custom particle renderer that bypasses the tracked builder and draw can have no motion even if its shader uses the attribute.
- Attribute 9 has to be available as a floating-point input. The mod cannot safely set a zero vector on a conflicting integer or double array.
- A new GPU particle subscription waits for the next published batch. If particles are frozen during a shader pack change, this can take until they thaw. A shared compute initialization failure logs `ap-gpu` and stops shared tracking. Ordinary and Storm draw errors are handled separately.

- Accelerated Rendering can still give a false vector for one frame when a renderer replaces one object with a nearby one, when a new object appears near the predicted position of an old one around a long frame, or when two draws reach different compute cycles of the same frame. The warning containing `turned out to be that draw` describes the last case. The message `draws in more than one compute cycle of a frame` alone is informational.
- A block entity that rereads its stacks while an item moves abruptly can lose that item's vector for a frame. A stack of the same item with different contents can be taken for the original stack.
- In one test setup with Accelerated Rendering 1.0.16, pressing F3+T twice led to `Buffer has been freed` and a return to the title screen, both with and without AR Velocity. The relevant Accelerated Rendering code was unchanged in 1.0.17.

## Build

See [BUILDING.md](BUILDING.md). The included compile-only stub lets you build without the MotionVectors provider. The stub classes stay out of the jar. The changes of each version are in [CHANGELOG.md](CHANGELOG.md).

## License And Credits

AR Velocity is licensed under the [GNU General Public License, version 3](LICENSE). The source files allow any later version as well.

- The motion vector math is adapted from the Iris velocity extension of Super Resolution by 187J3X1-114514, which is licensed under the GPL version 3.
- The two entity compute shaders are modified copies of shaders of Accelerated Rendering 1.0.14 by Argon4W (the originals are the same files in 1.0.16 and 1.0.17), which is distributed under the MIT License. See [LICENSE-AcceleratedRendering.txt](src/main/resources/LICENSE-AcceleratedRendering.txt).

## 简体中文

AR Velocity（`ar_velocity`）是一个仅客户端的 NeoForge 1.21.1 模组。它为实体、方块实体、它们携带的物品和粒子提供逐顶点运动矢量属性 `at_velocity`，供 Iris 光影包读取。这样，DLSS、FSR 和 TAA 在使用前一帧画面时，就能同时考虑镜头和物体本身的运动，减少拖影。

### 环境与安装

- 需要 Minecraft 1.21.1、NeoForge 21.1.x、Java 21、Iris 1.8.x 和 Accelerated Rendering 1.0.14 或更新版本。已核对 1.0.14、1.0.16 和 1.0.17 的 1.21.1-alpha 版挂点。Accelerated Rendering 的计算着色器路径需要 OpenGL 4.6。
- 光影包要在相应程序里读取位置 9 的浮点 `vec3 at_velocity`。要让粒子也有运动矢量，粒子程序本身就要读取这个属性。透明表面重叠时，由光影包决定每个像素采用哪一层的运动。
- Super Resolution（SR）可选。使用旧版 SR 0.9.2 的 Iris 扩展时，设置 `enable_iris_extension = true`。在已核对的 0.9.3-alpha.2+opengl 事件接口上，如果 SR 启动时没启用扩展，且属性和运动矢量挂点可用，本模组会在每次需要时注册 `SR_IRIS_EXT_VELOCITY=1`。本模组不定义 `SR_IRIS_EXT_ENABLED`。需要两个宏的光影包仍需从别处取得后一个宏。
- ParticleStorm 可选。`cpu-storm` 用 `@Pseudo` 挂接存在的粒子管理器。只有使用游戏粒子格式和相应绘制调用的 CPU 粒子才能接入。ThreeDimensionParticle 等使用自定义格式和独立着色器的绘制可能绕过这条路径。
- AsyncParticles 在 GPU 上绘制的粒子（包括 ParticleStorm 粒子）需要另一个模组提供 `pack.asynccompat.api.MotionVectors` v1。当前 Iris 管线有读取该属性的粒子程序时，本模组才检查接口方法和布局（四角、每顶点 44 字节、未知 ID 为 0），并调用 `subscribe(1, listener)`。接口缺失、不兼容或订阅失败时，日志会出现一条 `ap-gpu` 警告。CPU 粒子和实体仍可独立工作。
- 把 `ar_velocity-0.1.11.jar` 放进客户端的 `mods` 文件夹，不要同时安装 `at_velocity_port`。启动游戏、选择兼容的光影包并进入世界。发布的 jar 的 SHA-256 为 `492bec726d1cb6bb4edf76eb5ba86cd79eb8212b6b6b013b40c0536811d50d29`。

### 启动检查与日志

启动时检查 104 个静态挂点，包括类、方法、字段、指令和两份 Accelerated Rendering 着色器源码的 SHA-256。完整清单见 jar 内的 `META-INF/hooks/ar_velocity.json`，自行构建时也会生成 `out/HOOKS.md`。上面英文部分的启动日志示例列出了所有分支。

- `preflight eligible` 表示通过初步检查。`attribute` 绑定位置 9，`frame` 跟踪主视图和帧时间，`pipeline-readers`、`entity-readers` 和 `particle-readers` 检查当前管线的程序，`view-lifetime` 在退出世界或关闭游戏时释放资源。
- `cpu-upload` 跟踪网格和绘制，`cpu-entity` 匹配实体面片。`cpu-items`、`cpu-parts` 区分物品、左右手和模型部件。`cpu-fishing-face`、`cpu-orb-face`、`cpu-dragon-face` 分别跟踪鱼漂、经验球、末影龙火球朝向镜头的面片。
- `particle-layout` 检查粒子格式和渲染类型。`awaiting postApply: cpu-particle` 和 `optional postApply: cpu-storm` 要等其他模组的修改合并后才能确认。查找 `installed cpu-particle in net.minecraft.client.particle.ParticleEngine (postApply)`，安装 ParticleStorm 时另看 `installed cpu-storm in org.mesdag.particlestorm.particle.MolangParticleManager (postApply)`。安装成功后，还要看实际绘制时配对了多少顶点。
- `ap-gpu` 负责可选的 GPU 粒子接口。`subscribed to MotionVectors API v1` 表示订阅成功。普通粒子和 Storm 首次接受颜色绘制时分别记录 `first accepted AP ordinary color draw` 和 `first accepted AP Storm color draw`。
- `velocity` 负责 Accelerated Rendering 的计算路径，`entity-owner`、`block-entity-owner` 识别绘制对象，`decorated-renderers` 找到被包装的渲染器，`item-stacks` 区分方块实体上的物品堆。`active` 和 `velocity buffer in use` 描述这条计算路径。重载光影包时，短暂出现 `no program reads at_velocity any more` 属于正常现象。
- `[ar_velocity] hook unavailable: <part> -> <hook> (<reason>)` 指明缺失的挂点。该分支及依赖它的部分停用。启动时已知的失败列在 `backed off`，合并后和可选接口的警告可能稍后才出现。`macro` 监听器在模组构造时单独安装。`macro-log` 仅控制日志，本模组补注册宏时，每次加载外部光影包只记录一次 `registered SR_IRIS_EXT_VELOCITY=1`。

### 设置与工作原理

- 本模组没有游戏内配置文件。`-Darvelocity.disable=true` 关闭整个模组。旧的 `-Darvelocity.anyArVersion=true` 已失效。
- `-Darvelocity.coverage=true` 开启统计，每 10 秒最多一行。`cpu` 和 `particles` 中的 `v=` 为配对顶点数与记录顶点数，`draws=` 依次为有配对、读取属性和记录到的绘制次数。`particles` 统计 CPU 网格，跨 GPU 的结果可能延后入账。`coverage` 分支记录的 `ar` 是剔除前的输入。各项都不代表可见像素数。
- 速度等于当前帧的视空间顶点位置减去上一帧的视空间位置。未配对时为零，有效配对给 x 加 `1e-30`，让光影包能区分静止和缺少数据。
- Accelerated Rendering 用两帧模型到视空间的矩阵差计算运动。两个实体计算着色器把每顶点 12 字节的结果写入独立缓冲区（着色器存储绑定点 6），在实际绘制时接到属性 9。不修改顶点格式。没有相应读取程序时，Accelerated Rendering 使用原有程序。
- CPU 网格按写入顺序跟踪顶点。实体按所属对象、部件、渲染层、物品和有序纹理坐标匹配，粒子在切换贴图时仍按四角配对。索引排序不改变顶点顺序。绘制后恢复顶点数组和属性值。
- 有 v1 接口时，GPU 粒子的四角历史保留在显卡上。单个四边形在 CPU 和 GPU 间切换时，只有非零出生 ID、层和角序都一致，才能接续上一帧。共用历史只计入成功的颜色绘制区间，额外的深度绘制不重复计数。

### 实测与限制

**实体清晰度（0.1.3 和 0.1.4）。** 在一台机器上测试 0.1.3 时，通过 Super Resolution 0.9.2 使用 DLSS，倍率设为 3.0。开启运动矢量后，移动实体保留了静止时约 98% 的清晰度，未开启时约为 85%。在同一台机器、相同场景下对比 0.1.4 和 0.1.3，清晰度差异在测量误差范围内。0.1.4 还修正了营火上同类物品互换槽位时会有一帧运动矢量错误的问题。

**CPU 粒子（0.1.11）。** 在一台启用 Iris 和 AsyncParticles 的 Minecraft 1.21.1 客户端上，CPU 半透明队列中有 94 个 shriek 粒子。开启统计后，记录到的 99,280 个顶点中有 96,064 个成功配对（96.8%），其余为首次出现。记录总数约为预期的 93%，配对率只适用于已记录顶点。

同机分别运行 0.1.11 和 0.1.7 各四次，三组比较中 SR 的 GPU 每帧耗时分别增加 0.027、0.031 和 0.039 毫秒。整机负载为 79%–97%，重复运行 0.1.7 的整帧 CPU 耗时波动已超过 1.5% 的容差，无法据此判断 CPU 开销差异。

- 每帧只跟踪一个世界视图。传送门、镜子、全景的额外视图、阴影、第一人称手部和实体脚下的圆影没有独立运动矢量。游戏自身发起两次绘制时跟踪第一次，未发起时跟踪最先开始的世界绘制。两种选择切换时有一帧不配对。
- 扣除镜头移动后位移超过 8 格，或两帧间隔超过一秒，会中断配对。短距离传送仍可能被当成正常移动。CPU 实体路径要求 56 字节的 Iris 实体格式。相同面片交换顺序或大幅旋转时可能失去一帧矢量。已经提交的绘制无法撤回。
- Accelerated Rendering 中，邻近物体替换、长帧前后出现的新物体或同一帧分批计算可能产生一帧误配。方块实体重新读取物品堆时也可能暂时失去配对。日志里的 `turned out to be that draw` 指分批计算造成的误配，单独出现 `draws in more than one compute cycle of a frame` 只说明分批绘制。
- 属性 9 已被整数或双精度数组占用时，无法保证读到零。自定义渲染器绕过跟踪的缓冲区或绘制调用时，即使着色器读取属性也可能没有运动矢量。新订阅须等下一批 GPU 粒子发布，冻结时可能要等到解冻。共用计算初始化失败时记录 `ap-gpu` 并停用共用路径，普通粒子和 Storm 的绘制错误分别处理。
- 模组依赖 Iris 与 Accelerated Rendering 的内部实现，更新后请检查画面。曾在一个使用 Accelerated Rendering 1.0.16 的环境中连续两次按 F3+T 后出现 `Buffer has been freed` 并返回标题画面，安装与未安装本模组时都出现过。1.0.17 的相关代码相同。

构建方法见 [BUILDING.md](BUILDING.md)，版本变化见 [CHANGELOG.md](CHANGELOG.md)。源码附带仅供编译的 MotionVectors 接口声明，构建时不需要提供该接口的模组。这些声明编译出的类不会打包进 jar。

本模组不联网、不写文件。许可证为 GPL 第 3 版，源码也允许后续版本。运动矢量算法改编自 187J3X1-114514 的 Super Resolution Iris 扩展，两个实体计算着色器改编自 Argon4W 的 Accelerated Rendering（MIT 许可证）。

这是非官方的社区模组，与上述项目无关，也未获得它们的认可。出现问题请不要向这些项目反馈。
