# AR Velocity

AR Velocity (`ar_velocity`) is a client-side NeoForge 1.21.1 mod. It gives Iris shader packs a per-vertex motion vector attribute, `at_velocity`, for everything Accelerated Rendering draws through its compute path: entities, block entities and the items they carry. Its purpose is to stop moving entities from ghosting under temporal upscalers.

This is an unofficial community mod. It is not affiliated with or endorsed by the authors of Accelerated Rendering, Iris or Super Resolution. Please do not report problems with it to those projects.

## Why

Temporal upscalers and temporal anti-aliasing (DLSS, FSR, TAA) build each frame from the frames before it. To find where a pixel was one frame ago they need a motion vector for every pixel, and for a moving model a shader pack can only work that out when it is told, per vertex, how far the vertex went since the previous frame. Super Resolution's Iris velocity extension defines the vertex attribute `at_velocity` for this.

Accelerated Rendering moves entity vertices in compute shaders on the GPU. Their final positions never exist on the CPU, so nothing on the CPU can provide their motion. Without it a moving entity is handled like static geometry: it blurs and leaves a trail.

AR Velocity computes the motion vector where the vertex is transformed, in the same compute pass.

## Supported Environment

- Minecraft 1.21.1, NeoForge 21.1.x, Java 21. Client only.
- Accelerated Rendering 1.0.14 or newer for Minecraft 1.21.1. Verified with the builds `1.0.14-1.21.1-alpha`, `1.0.16-1.21.1-alpha` and `1.0.17-1.21.1-alpha`. With any build the mod checks at startup that the places it hooks into are there; see Startup Check.
- Iris 1.8.x for NeoForge.
- Super Resolution 0.9.2 with `enable_iris_extension = true` in the root of its config.
- A shader pack that reads `at_velocity` behind the macros `SR_IRIS_EXT_ENABLED` / `SR_IRIS_EXT_VELOCITY`.
- OpenGL 4.6, as for the compute shaders of Accelerated Rendering itself.

## Installation

1. Install the mods listed above and set `enable_iris_extension = true` in the config of Super Resolution.
2. Place `ar_velocity-0.1.7.jar` in the client's `mods` directory. SHA-256 of the released jar: `1727a55da9e37cf5d4316e2a4ce31f96aea2b6e63abf60412d80286fe6df4e7d`.
3. Start the game and select a shader pack that reads `at_velocity`.

The log then holds, among others, these lines:

```text
ar_velocity: hook check: all 50 hooks present; branches applied: attribute, velocity, entity-owner, block-entity-owner, decorated-renderers, item-stacks
ar_velocity: active; at_velocity is vertex attribute 9, fed from a per-vertex buffer (shader storage binding 6) ...
ar_velocity: the level render the game itself makes in a frame (GameRenderer.render -> renderLevel -> LevelRenderer.renderLevel) is the one whose draws get motion vectors, while a shader pack program reads them; two frames are compared by the timer of the game, and a pause is one second of real time
ar_velocity: a program that reads at_velocity from attribute 9 is in use (first: ...)
ar_velocity: velocity buffer in use (12 bytes per vertex of the entity vertex buffer)
```

The third line comes once, when a world is first entered. `ar_velocity: no program reads at_velocity any more` appears around every shader pack reload, at a change of dimension and on leaving a world, and is expected; the line `... is in use` follows it when a program reads the attribute again.

The following lines are logged once each, when something is not as usual:

- A warning `[ar_velocity] hook unavailable: <part> -> <hook> (<what is missing>)` names a place in Iris, Accelerated Rendering or the game that the mod hooks into and that is not there as this build expects it. The part that needs it stays off, with the parts that need that part, and the information line of the hook check names them; see Startup Check.
- An error that contains `no motion vectors` (it begins with `ar_velocity: inactive` or `ar_velocity: no motion vectors from now on`) says what the mod did not find in the installed Iris or Accelerated Rendering while the game runs. The mod then writes no motion vectors.
- The warnings `ar_velocity: the level is drawn more than once in a frame ...` and `ar_velocity: a frame of the game had a level render, but none made by the game's own call ...` say that the level is drawn a second time in a frame, or not by the game's own call; see Known Limitations.
- The information line `ar_velocity: a renderer (..., for ...) draws in more than one compute cycle of a frame` and the warning that a later draw `turned out to be that draw` are explained under Known Limitations as well.

## Settings

There is no config file. One JVM argument exists:

- `-Darvelocity.disable=true` switches the mod off: no mixin is applied and nothing else of the mod runs.

`-Darvelocity.anyArVersion=true`, which 0.1.5 and 0.1.6 read, is no longer read: the startup check covers every build of Accelerated Rendering.

## Startup Check

Before any of its mixins is applied, the mod reads the class files of Iris, Accelerated Rendering and the game, without loading them, and checks every place it hooks into: each class, method and field it uses, whether each of them can still be used the way the mod uses it (public, static or not), and the instruction each of its mixins attaches to. It also checks the two compute shaders of Accelerated Rendering that its own two are made from, by their SHA-256. The list of these hooks is in the jar as `META-INF/hooks/ar_velocity.json`; `build.py` writes the same list in readable form to `out/HOOKS.md`.

The mod is made of parts, each applied whole or not at all:

| Part | Needs | What it does | When it stays off |
|---|---|---|---|
| `attribute` | - | binds `at_velocity` to vertex attribute 9 | `at_velocity` is left to the shader linker, as without this mod |
| `velocity` | `attribute` | computes the motion vectors and hands them to the shader pack | no motion vectors; programs read (0, 0, 0) |
| `entity-owner` | `velocity` | tells which entity a draw is made for | entities get no motion vectors |
| `block-entity-owner` | `velocity` | tells which block entity a draw is made for | block entities and the items on them get none |
| `decorated-renderers` | `velocity` | finds the renderer inside one that Accelerated Rendering wraps around it for a single call (outlines, sprites, decals) | draws through such a wrapper get none |
| `item-stacks` | `block-entity-owner` | tells the items on a block entity apart by their stack | those items are paired as the items an entity holds are, without their stack |

When every hook is there, the log has the one information line `ar_velocity: hook check: all ... hooks present; ...` shown above, and nothing else about the check. When a hook is missing, its part and the parts that need it stay off, everything else is applied, and the log has one warning per missing hook and the information line names the parts left off, for example:

```text
[ar_velocity] hook unavailable: velocity -> com/github/argon4w/acceleratedrendering/core/buffers/accelerated/AcceleratedRingBuffers$Buffers#reserveSharing()J (LDC 112L)
ar_velocity: hook check: 1 of 50 hooks unavailable; branches applied: attribute; backed off: velocity (hook unavailable), entity-owner (needs velocity), block-entity-owner (needs velocity), decorated-renderers (needs velocity), item-stacks (needs block-entity-owner)
```

The game starts as usual in every case. If the check itself cannot be made, the mod logs one warning, `ar_velocity: the hooks in Iris, Accelerated Rendering and the game could not be checked before use, so only the binding of at_velocity is applied: ...`, and applies only the part `attribute`: no motion vectors, and nothing of Iris and Accelerated Rendering is changed.

## How It Works

- `at_velocity` is bound to vertex attribute 9 in every shader program whose vertex format leaves that location free. A program that gets no motion vectors reads (0, 0, 0), which shader packs take as "no data".
- For every draw, a second entry is put behind the transform entry of the draw in Accelerated Rendering's own per-draw buffer: the difference between the model-to-view matrix of the draw now and that of the same draw one frame ago. The draw of the previous frame is found in a history kept per entity or block entity and per renderer object (a model part, a bone), compared in world space with the camera movement taken out.
- Two compute shaders, modified copies of the two with which Accelerated Rendering writes Iris entity vertices, multiply each vertex with that difference and write the result, 12 bytes per vertex, into a separate buffer at the index of the vertex.
- That buffer is attached to the vertex array Accelerated Rendering draws with, as attribute 9.

All of this happens only while a shader pack program really reads the attribute. A draw gets no motion vector when it has no counterpart in the previous frame, when the pairing is not plausible, and in the shadow and hand passes.

## What It Does Not Do

- It changes no vertex format.
- It replaces no shader or program of Accelerated Rendering: its two programs are loaded next to them under names of their own and run in their place only for vertices that get motion vectors.
- With no shader pack, or one that does not read `at_velocity`, Accelerated Rendering runs exactly as it does without this mod.
- It gives no motion vectors to anything Accelerated Rendering does not draw through its compute path.
- It has no network access and writes no files.

## Measured Results

Measured on one machine, not a benchmark: under DLSS through Super Resolution 0.9.2 at ratio 3.0, a moving entity kept about 98 % of the sharpness it has when it stands still, against about 85 % without the motion vectors. Version 0.1.4 was compared with 0.1.3 in the same test scenes on that machine: the sharpness figures were the same within noise, and items of one kind that swap slots on a campfire no longer get a false motion vector for a frame.

## Known Limitations

- The mod refers to internals of Accelerated Rendering and of Iris. It is verified with three builds of Accelerated Rendering, 1.0.14, 1.0.16 and 1.0.17. With another build it applies the parts whose hooks the startup check finds (see Startup Check); the mod loader does not refuse the version, as it did up to 0.1.4. The check proves that the places the mod hooks into are there, not that the build draws the same way, so look at the picture after an update of Accelerated Rendering.
- Only one view gets motion vectors: the level render the game itself makes in a frame. A second view drawn before, after or inside it (another camera, a portal, a mirror, a panorama) gets none and does not take them from the player's view. A mod that makes the game's own call twice in a frame makes two such renders, which nothing tells apart: the first is followed, and when that is the mod's view, the player's view gets no motion vectors; when the mod does so only in some frames, motion vectors can be false in the frames around each change. In a frame in which the game's own call is not made, the level render that starts first is followed, with one warning; the first such frame after frames with the game's own call gets no motion vectors, and neither does the first frame after each change between the two.
- A draw that goes more than 8 blocks in one frame (a teleport) and every draw in a frame that begins more than one second of real time after the one before it, at any tick rate, get no motion vector for that frame.
- A motion vector can be false for one frame in three cases:
  - A renderer that draws once per frame for changing things, when the thing is replaced by another one less than 4 blocks away. An item on a block entity (a belt, a campfire slot) is told apart by its stack: an equal stack in another object, or a stack of another item, in the place of one that had stayed the same is taken for it only where the old one could have been itself (within half a block of an item at rest). A stack of the same item with other content is still taken for the stack that was there.
  - A thing that newly appears among several draws of one renderer right around a single very long frame, close to where an old thing was heading. In the frame after the long one, close means within half a block, or within twice the distance the old thing covers in that frame.
  - A new thing that a renderer draws at an earlier point of the frame than the old one and within 4 blocks of it, when the two draws reach the compute programs in different compute cycles of the frame, so that the first can no longer be taken back. A compute cycle ends each time Accelerated Rendering hands the draws it has collected to its compute programs, which can be more than once in a frame.
- An item on a block entity gets no motion vector for a frame in which the block entity reads its stacks again while the item moves abruptly: the equal stack in another object cannot be told from the next item taking its place.
- The blob shadow under an entity gets no motion vector.
- Seen while testing, and not caused by this mod: in one test setup Accelerated Rendering 1.0.16 ended the second resource reload of a session (F3+T pressed twice) with `Buffer has been freed` in the log and returned the player to the title screen. This happened with this mod installed and without it. The code of Accelerated Rendering involved is the same in 1.0.17.
- Once per session the log may warn that the first draw of a renderer was given a motion vector and a draw of a later compute cycle "turned out to be that draw". That is the third case above: one draw had a false motion vector in one frame, and for that owner the renderer is held to the rules for several draws from then on. The information line about a renderer that "draws in more than one compute cycle of a frame" does not mean that anything went wrong.

## Build

See [BUILDING.md](BUILDING.md). The changes of each version are in [CHANGELOG.md](CHANGELOG.md).

## License And Credits

AR Velocity is licensed under the [GNU General Public License, version 3](LICENSE); the source files allow any later version as well.

- The motion vector math is adapted from the Iris velocity extension of Super Resolution by 187J3X1-114514, which is licensed under the GPL version 3.
- The two compute shaders are modified copies of shaders of Accelerated Rendering 1.0.14 by Argon4W (the originals are the same files in 1.0.16 and 1.0.17), which is distributed under the MIT License; see [LICENSE-AcceleratedRendering.txt](src/main/resources/LICENSE-AcceleratedRendering.txt).

## 简体中文

AR Velocity（`ar_velocity`）是一个仅客户端的 NeoForge 1.21.1 模组。它为 Accelerated Rendering 通过计算着色器绘制的实体、方块实体及其携带的物品提供逐顶点运动矢量属性 `at_velocity`，供 Iris 光影包读取，用来消除 DLSS、FSR、TAA 等时域超分辨率和抗锯齿下移动实体的拖影。

- 需要：Minecraft 1.21.1、NeoForge 21.1.x、Accelerated Rendering 1.0.14 或更新版本（已验证 `1.0.14-1.21.1-alpha`、`1.0.16-1.21.1-alpha`、`1.0.17-1.21.1-alpha`）、Iris 1.8.x、Super Resolution 0.9.2（配置文件根部设置 `enable_iris_extension = true`），以及在宏 `SR_IRIS_EXT_ENABLED` / `SR_IRIS_EXT_VELOCITY` 下读取 `at_velocity` 的光影包。
- 安装：把 `ar_velocity-0.1.7.jar` 放进客户端的 `mods` 文件夹。发布的 jar 文件的 SHA-256 为 `1727a55da9e37cf5d4316e2a4ce31f96aea2b6e63abf60412d80286fe6df4e7d`。
- 关闭：加上 JVM 参数 `-Darvelocity.disable=true`。
- 启动检查：应用任何 mixin 之前，本模组会检查它在 Iris、Accelerated Rendering 和游戏中挂接的每一处（类、方法、字段、mixin 注入的指令，以及两个着色器源文件的 SHA-256；清单见 jar 中的 `META-INF/hooks/ar_velocity.json`）。全部存在时只输出一条信息；缺少某一处时，只有依赖它的部分停用，每缺一处输出一条警告 `[ar_velocity] hook unavailable: ...`，游戏照常启动。不再有版本检查，`-Darvelocity.anyArVersion=true` 已不再读取。更新 Accelerated Rendering 后请先确认画面正常。
- 不修改任何顶点格式；光影包不读取该属性时，Accelerated Rendering 保持原样运行。
- 许可证：GPL-3.0。运动矢量的算法改编自 Super Resolution 的 Iris velocity 扩展；两个计算着色器修改自 Accelerated Rendering（MIT 许可证）。
- 这是非官方的社区模组，与上述项目无关，也未获得它们的认可；出现问题请不要向这些项目反馈。
