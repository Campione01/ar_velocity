# Changelog

## 0.1.11

- CPU particles can get motion vectors again when another mod moves the call that draws each particle into a helper method or wraps the buffer it draws into. The mod follows the call and keeps the time the other mod chose for the particle.
- Particles that ParticleStorm draws on the CPU in its own loop can get motion vectors too, when they use the game's particle vertex format and a particle shader that reads `at_velocity`. This does not cover particles drawn separately with a custom vertex format and shader.
- For eligible hooks the startup check now says `awaiting postApply: cpu-particle` and `optional postApply: cpu-storm`. The lines `ar_velocity: installed cpu-particle in net.minecraft.client.particle.ParticleEngine (postApply)` and `ar_velocity: installed cpu-storm in org.mesdag.particlestorm.particle.MolangParticleManager (postApply)` each confirm that the hook was installed. For the number of CPU particle vertices paired with the previous frame, see `particles[v=` in the coverage log.
- When Iris asks for the macros several times while loading a shader pack, the mod still supplies the macro each time it is needed. It logs `ar_velocity: registered SR_IRIS_EXT_VELOCITY=1` only once per load.

## 0.1.10

- Motion vectors are now available for particle quads that AsyncParticles draws on the GPU with OpenGL, including those of ParticleStorm. This needs `pack.asynccompat.api.MotionVectors` v1, provided by another mod. The mod looks for it only when a particle shader in the current Iris pipeline reads `at_velocity`.
- A particle drawn as a single quad can keep its motion vectors when it switches between CPU and GPU drawing in either direction. Both frames must have the same nonzero particle ID, layer and order of the four corners. A particle that jumps too far gets zero for that frame and can be followed again from its new position.
- The log says `ar_velocity: subscribed to MotionVectors API v1` on subscription. The first color draw accepted for each kind of particle is logged separately as `ar_velocity: first accepted AP ordinary color draw (<count> particles)` or `ar_velocity: first accepted AP Storm color draw (<count> particles)`. Drawing the same particles again for depth alone does not count twice.
- If the API is missing or the subscription fails, one warning starts with `[ar_velocity] hook unavailable: ap-gpu ->`. CPU motion vectors and those of Accelerated Rendering still work.

## 0.1.9

- Entities, block entities and particles whose vertices the game builds on the CPU can now get motion vectors in the player's view. The shader that draws them must read `at_velocity` as a `vec3` at vertex attribute 9. A shader left over from another Iris pipeline no longer turns motion vectors on.
- The mod tells model parts apart and keeps track of which hand holds an item. If identical faces trade places and the pairing is no longer clear, that group gets zero for the frame. Fishing bobbers, experience orbs and dragon fireballs keep their motion vectors as they turn to face the camera.
- The mod follows the four corners of a particle as it spins, changes size or changes its sprite. A new particle gets zero even if it takes another particle's place in the batch.
- The new JVM argument `-Darvelocity.coverage=true` logs a line beginning with `ar_velocity: coverage frames=` at most once every ten seconds. The figures under `cpu[v=`, `particles[v=` and `ar[v=` give paired and total vertices submitted for drawing, before clipping. They do not measure how much of the screen was covered.

## 0.1.8

- With Super Resolution's Iris extension switched off at startup, the mod now registers `SR_IRIS_EXT_VELOCITY=1` through `irisapi` when both the attribute and velocity hooks are available. With the extension switched on, Super Resolution supplies the macro itself. This mod never defines `SR_IRIS_EXT_ENABLED`.
- Super Resolution is optional. If it or a hook needed to register the macro is missing, the mod logs one warning beginning with `[ar_velocity] hook unavailable: macro ->`. The other parts of the mod keep working.

## 0.1.7

- The check of the Accelerated Rendering version is gone. At startup the mod checks instead every place it hooks into in Iris, Accelerated Rendering and the game (the classes, methods and fields it uses and the instructions its mixins attach to) and, by their SHA-256, the two shader sources of Accelerated Rendering its own compute shaders are made from. The list is in the jar, `META-INF/hooks/ar_velocity.json`.
- The mod is applied in parts: the binding of `at_velocity`, the motion vectors, entities, block entities, wrapped renderers and item stacks. A part whose hooks are all there is applied whole. A part with a missing hook stays off, with the parts that need it, and the rest works. One warning per missing hook, `[ar_velocity] hook unavailable: <part> -> <hook> (<what is missing>)`, replaces the error of 0.1.5 and 0.1.6, and one information line, `ar_velocity: hook check: ...`, names the parts applied. The game starts in every case.
- If the check itself cannot be made, only the binding of `at_velocity` is applied and one warning says so; 0.1.6 applied everything in that case.
- `-Darvelocity.anyArVersion=true` is no longer read. `-Darvelocity.disable=true` stays.
- With Accelerated Rendering 1.0.14, 1.0.16 and 1.0.17 every hook is there and the mod works as 0.1.6 does: how motion vectors are computed has not changed.

## 0.1.6

- Verified with Accelerated Rendering 1.0.17 (`1.0.17-1.21.1-alpha`) as well as 1.0.14 and 1.0.16. How motion vectors are computed has not changed: 1.0.17 differs from 1.0.16 only in freeing one more buffer when the game closes, and every class of Accelerated Rendering this mod uses is the same in both.
- The error logged next to a build of Accelerated Rendering this version is not verified with lists the verified builds as one sentence ("1.0.14-1.21.1-alpha, 1.0.16-1.21.1-alpha and 1.0.17-1.21.1-alpha").

## 0.1.5

- Works with Accelerated Rendering 1.0.16 (`1.0.16-1.21.1-alpha`) as well as 1.0.14. How motion vectors are computed has not changed.
- The mod loader no longer refuses another version of Accelerated Rendering: the dependency is `1.0.14-1.21.1-alpha` or newer. Up to 0.1.4 the game did not start once Accelerated Rendering had been updated.
- With a build of Accelerated Rendering this version is not verified with, the game starts and the mod stays inert: only the binding of `at_velocity` to vertex attribute 9 is applied, no motion vectors are written, Accelerated Rendering is left as it is, and one error in the log names the installed version and the verified ones.
- New JVM argument `-Darvelocity.anyArVersion=true`: lifts that version check, so that only the check of the members of Iris and Accelerated Rendering the mod uses decides.

## 0.1.4

- Two frames are compared by the game's own timer. A frame that is long because the game ticks long is no longer taken for long one frame early. The timer is counted in every frame, also in one in which another mod has switched the level render off (a map screen).
- A pause is still one second of real time, at any tick rate: a frame that begins more than a second after the one before it is not paired with it.
- The view that gets motion vectors is the level render the game itself makes in a frame. A second view drawn before, after or inside it (another camera, a portal, a mirror, a panorama) gets none and no longer takes them from the player's view. A mod that makes the game's own call twice in a frame makes two such renders, and the first is followed, as before. In a frame in which the game's own call is not made, the level render that starts first is followed, with one warning; the first such frame after frames with the game's own call gets no motion vectors, and the first frame after each change has none either.
- In the frame after a long one, a new thing is no longer taken for an old one several blocks away.
- A single draw of an item on a block entity (a belt, a campfire) is told apart by its stack: an equal stack in another object, or a stack of another item, in the place of one that had stayed the same is no longer taken for it up to 4 blocks away. A stack of the same item with other content is taken for the same stack changed. A block entity that reads its stacks again while one of them moves abruptly loses the motion vector of that item for that frame. What an entity holds is not told apart by its stack, as in 0.1.3.
- Draws a renderer makes after the compute programs have been given its earlier ones are another compute cycle of the frame; the rule for a renderer that draws once holds for each cycle, and a later cycle takes nothing back. The warning about a motion vector that "could not be taken back", and the restriction that came with it, remain for the one case in which they are true: a new thing drawn at an earlier point of the frame than the old one, within 4 blocks of it. The warning now reads "... turned out to be that draw ...". A new information line names, once, a renderer that draws in more than one compute cycle of a frame.
- The lines that say the mod is active, or why it is inactive, are logged once, by the render thread. A new line, logged once when a world is entered, names the view that gets motion vectors and says how frames are compared.

## 0.1.3

Replaces 0.1.1. Version 0.1.2 was not released; its changes are part of this version.

- Motion vectors are written only while a shader pack program really reads `at_velocity`. In every other case Accelerated Rendering runs its own programs, as it does without this mod.
- A renderer that draws once per frame for its owner (a model part, a bone) keeps its motion vector through a swing, a start from rest and a long frame: up to 4 blocks per frame, or three times as far as it went the frame before, whichever is more.
- The length of a frame is taken into account. After a long frame a draw is expected to be as much further on as the frame was longer, and a frame that begins more than one second after the one before it is not paired with it.
- When a second draw of the same renderer follows in a frame, the motion vector the first one was given is judged again and taken back if it does not hold.
- A shader program that was dropped without being closed no longer counts as a reader of `at_velocity` once it has been collected, and a program that failed to link is not counted at all.

## 0.1.1

- `at_velocity` is bound to vertex attribute 9 in every shader program whose vertex format leaves that location free, whatever Accelerated Rendering and Iris are doing. A program that gets no motion vectors reads (0, 0, 0) instead of an unrelated vertex array.
- A draw is paired with a draw of the previous frame per owner and renderer, compared in world space with the camera movement taken out. A pairing that is not plausible gives no motion vector for that frame instead of a false one.
- Only draws of exactly the previous frame are paired.
- The members of Iris and Accelerated Rendering that the mod uses are checked at start-up. If one is missing, the mod stays inert and logs one error instead of failing in the middle of a frame.

## 0.1.0

- First version: per-vertex motion vectors (`at_velocity`) for what Accelerated Rendering draws through its compute path with an Iris shader pack. No vertex format is changed: two modified compute shaders write the vectors into a buffer of their own, which is attached to vertex attribute 9.
- `-Darvelocity.disable=true` switches the mod off.
