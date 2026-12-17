# Building AR Velocity

There is no Gradle project. `build.py` calls `javac --release 21` and `jar` directly. NeoForge 1.21.1 runs Mojang names, so the classes are used as compiled, without remapping.

## What Is Needed

- Python 3.8 or newer and a JDK 21 or newer. The released jar was built with Microsoft JDK 21.0.11.
- A Minecraft 1.21.1 installation with NeoForge 21.1.x. Set `minecraft_libraries` to its `libraries` folder and `version_json` to the version manifest of its NeoForge profile. If the launcher lists the vanilla libraries separately, give both manifests as a list. The build uses the ASM, ASM Tree and ASM Analysis jars listed there.
- The NeoForge universal jar of that installation. The script takes MixinExtras out of this jar.
- The Minecraft and NeoForge classes in one jar with Mojang names. The NeoForge ModDevGradle plugin writes this file to `build/moddev/artifacts/neoforge-<version>-merged.jar` in projects set up for that version.
- Iris 1.8.x for NeoForge 1.21.1 and Accelerated Rendering for Minecraft 1.21.1. The release was compiled against a snapshot of Iris 1.8.13 and `acceleratedrendering-1.0.14-1.21.1-alpha.jar`.

The source tree includes a compile-only stub at [stubs/pack/asynccompat/api/MotionVectors.java](stubs/pack/asynccompat/api/MotionVectors.java). The build compiles it first into `work/stubs/` and puts that directory on the class path only for javac. No stub class goes into the mod jar. You can build without the provider. At run time, GPU particle motion still requires another mod to supply `pack.asynccompat.api.MotionVectors` v1.

The source build needs neither ParticleStorm nor Super Resolution. The ParticleStorm target uses `@Pseudo`. The Super Resolution event API is resolved at run time. Only the Windows x64 natives are taken from the manifest, and the script has only been run on Windows.

## Steps

1. Copy `build.example.json` to `build.json` and replace the `path/to/...` placeholders. Use absolute paths or paths relative to this folder. Forward slashes work on Windows. The `_about` entry explains each setting and may stay or go. The script still reads `build.local.json` when `build.json` is absent. Git ignores both.
2. Run `python build.py` or `python build.py --quiet` to omit the jar listing.
3. The mod is `out/ar_velocity-0.1.11.jar`. The build also writes `out/HOOKS.md`.

The script reads the supplied inputs and writes only to `out/` and `work/` in this folder. Keep the repository in a path containing only ASCII characters. The JDK reads the source list using the platform code page. The heap limits are 2 GiB for javac, 1 GiB for jar and 256 MiB for the hooks manifest writer.

## Reproducing The Released Jar

The released `ar_velocity-0.1.11.jar` is 218,070 bytes. Its SHA-256 is `492bec726d1cb6bb4edf76eb5ba86cd79eb8212b6b6b013b40c0536811d50d29`.

With the release inputs, including NeoForge 21.1.227 for compilation, compare the names and uncompressed bytes of the 105 files (96 class files, seven resources, the jar manifest and the hooks manifest). The archive also has 13 directory entries. Entry timestamps can change the SHA-256 of the whole jar without changing any file in it.

## Hooks

`tools/HooksManifest.java` reads `arvelocity.VelocityLinkage` from the compiled classes and writes both the schema 1 manifest at `META-INF/hooks/ar_velocity.json` in the jar and the readable list at `out/HOOKS.md`. The 108 entries consist of 42 for Accelerated Rendering, 24 for Iris, 38 for Minecraft, three for the Super Resolution macro listener and one for the optional ParticleStorm target. The first three groups make up the 104 static startup checks.

The verified builds recorded in the manifest are release data. The Minecraft entry refers to the patched NeoForge 21.1.268 client used to check the hooks. Compilation used the 21.1.227 merged jar. The optional ParticleStorm entry has no pinned build. The GPU particle API is checked separately when a particle shader reads the attribute.

## Shaders

The two compute shaders under `src/main/resources/assets/ar_velocity/shaders` are modified copies of the Iris entity vertex transform and mesh uploading shaders of Accelerated Rendering 1.0.14 (MIT License, see [LICENSE-AcceleratedRendering.txt](src/main/resources/LICENSE-AcceleratedRendering.txt)). They keep the original CRLF line endings and have no final newline. The particle compute shader is `src/main/resources/assets/ar_velocity/particle_motion.comp`.

`.gitattributes` preserves the bytes under `src/main`. The build checks the SHA-256 of all three shader files and packages them as supplied.

## Tests

The offline test suite is not part of this repository.
