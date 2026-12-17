/*
 * ar_velocity: per-vertex motion vectors (at_velocity) for the compute path of Accelerated Rendering.
 * The motion vector math is adapted from the Iris velocity extension of Super Resolution,
 * Copyright (c) 2025-2026. 187J3X1-114514.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package arvelocity;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The hook table: every place of Accelerated Rendering, Iris and the game this mod relies on, by branch. The
 * mixins of a branch are applied only when every hook of the branch, and every branch it needs, is there; the
 * attribute binding is a branch of its own. A hook is a class, a method the mixins inject into with the
 * instructions they anchor on, the fields and methods the code and the mixins use, or the one resource of a host
 * this mod derives a file from. Everything is read from class bytes and resource bytes; no class is loaded.
 *
 * The manifest META-INF/hooks/ar_velocity.json is written from this table at build time; verify.py compares the
 * table with the references compiled into the mod and with the mixin annotations, both ways.
 */
public final class VelocityLinkage {
    public static final String ADDON = "ar_velocity";

    public static final String AR = "acceleratedrendering";
    public static final String IRIS = "iris";
    public static final String MINECRAFT = "minecraft";

    public static final String ATTRIBUTE = "attribute";
    public static final String FRAME = "frame";
    public static final String CPU_READERS = "pipeline-readers";
    public static final String ENTITY_KEYS = "entity-readers";
    public static final String CPU_ITEMS = "cpu-items";
    public static final String CPU_PARTS = "cpu-parts";
    public static final String LIFETIME = "view-lifetime";
    public static final String PARTICLE_KEYS = "particle-readers";
    public static final String AP_GPU = "ap-gpu";
    public static final String CPU_UPLOAD = "cpu-upload";
    public static final String CPU_ENTITY = "cpu-entity";
    public static final String PARTICLE_LAYOUT = "particle-layout";
    public static final String CPU_STORM = "cpu-storm";
    public static final String CPU_PARTICLE = "cpu-particle";
    public static final String MACRO_LOG = "macro-log";
    public static final String COVERAGE = "coverage";
    public static final String VELOCITY = "velocity";
    public static final String ENTITY_OWNER = "entity-owner";
    public static final String BLOCK_ENTITY_OWNER = "block-entity-owner";
    public static final String DECORATED_RENDERERS = "decorated-renderers";
    public static final String ITEM_STACKS = "item-stacks";

    /** A branch: its mixins (as named in the mixin config) and the branch it cannot work without (or null). */
    public record Branch(String name, String requires, List<String> mixins) {
    }

    /**
     * An instruction a mixin or the code anchors on: INVOKE or FIELD (owner, name, descriptor), or LDC (the type of the
     * constant as owner, I, J, F, D or java/lang/String, and its value as desc: owner J, desc 112 for the long 112).
     */
    public record Anchor(String type, String owner, String name, String desc) {
        @Override
        public String toString() {
            return type.equals("LDC") ? "LDC " + desc + (owner.equals("J") ? "L" : "") : type + " " + owner + "#" + name + desc;
        }
    }

    /**
     * A field or method that has to be there with this descriptor (in the class or what it extends), with the modifiers
     * in access: "public", "static", "final" have to be set, "!static" has to be clear (what the compiled call sites need).
     */
    public record Member(String kind, String owner, String name, String desc, List<String> access) {
        @Override
        public String toString() {
            return kind + " " + owner + "#" + name + " " + desc;
        }
    }

    /**
     * A hook of kind mixin (a target class, and a method with its anchors when method is not empty), api (a class
     * the code uses, with its members) or resource (owner = host modId, method = path in the host jar, desc = SHA-256).
     */
    public record Hook(String branch, String host, String kind, String owner, String method, String desc, List<Anchor> anchors, List<Member> members) {
        public String where() {
            return kind.equals("resource") ? owner + "#" + method : method.isEmpty() ? owner : owner + "#" + method + desc;
        }
    }

    /** Hands out the class file of a class by its internal name, without loading the class; null when there is none. */
    public interface Classes {
        ClassNode get(String internalName) throws Exception;
    }

    /** Hands out a resource of an installed mod; null when there is none. */
    public interface Resources {
        byte[] get(String modId, String path) throws Exception;
    }

    /** What the check found: the WARN lines, the branches that may be applied and those that back off, with why. */
    public record Result(List<String> warnings, Set<String> applied, Map<String, String> backedOff, int hooks, int unavailable) {
        public String summary() {
            StringBuilder line = new StringBuilder("ar_velocity: hook check: ");
            line.append(unavailable == 0 ? "all " + hooks + " static hooks present" : unavailable + " of " + hooks + " hooks unavailable");
            // Only the transformed class can certify a particle call site.
            List<String> checked = new ArrayList<>(applied);
            boolean pending = checked.remove(CPU_PARTICLE);
            boolean optional = checked.remove(CPU_STORM);
            line.append("; preflight eligible: ").append(checked.isEmpty() ? "none" : String.join(", ", checked));
            if (pending) line.append("; awaiting postApply: ").append(CPU_PARTICLE);
            if (optional) line.append("; optional postApply: ").append(CPU_STORM);
            if (!backedOff.isEmpty()) {
                List<String> off = new ArrayList<>();
                backedOff.forEach((branch, why) -> off.add(branch + " (" + why + ")"));
                line.append("; backed off: ").append(String.join(", ", off));
            }
            return line.toString();
        }
    }

    private static final String I = "net/irisshaders/iris/";
    private static final String A = "com/github/argon4w/acceleratedrendering/";

    private static final String HAND_RENDERER = I + "pathways/HandRenderer";
    private static final String CAPTURED_STATE = I + "uniforms/CapturedRenderingState";
    private static final String IRIS_API = I + "api/v0/IrisApi";
    private static final String BUILDER = A + "core/buffers/accelerated/builders/AcceleratedBufferBuilder";
    private static final String BUFFERS = A + "core/buffers/accelerated/AcceleratedRingBuffers$Buffers";
    private static final String MUTABLE_BUFFER = A + "core/backends/buffers/MutableBuffer";
    private static final String MAPPED_BUFFER = A + "core/backends/buffers/MappedBuffer";
    private static final String LAYOUT = A + "core/buffers/memory/VertexLayout";
    private static final String OVERRIDE = A + "core/programs/overrides/ProgramOverride";
    private static final String TRANSFORM_OVERRIDE = A + "core/programs/overrides/ITransformOverride";
    private static final String UPLOADING_OVERRIDE = A + "core/programs/overrides/IUploadingOverride";
    private static final String TRANSFORM_PROGRAM = A + "core/programs/dispatchers/TransformProgramDispatcher$Default";
    private static final String UPLOADING_PROGRAM = A + "core/programs/dispatchers/meshes/MeshUploadingProgramDispatcher$Default";
    private static final String TRANSFORM_DISPATCHER = A + "core/programs/dispatchers/TransformProgramDispatcher";
    private static final String UPLOADING_DISPATCHER = A + "core/programs/dispatchers/meshes/MeshUploadingProgramDispatcher";
    private static final String BARRIER_FLAGS = A + "core/backends/programs/BarrierFlags";
    private static final String ITEM_CONTEXT = A + "features/items/contexts/AcceleratedModelRenderContext";
    private static final String RENDERER = A + "core/buffers/accelerated/renderers/IAcceleratedRenderer";
    private static final String STAGING_BUFFER = A + "core/buffers/accelerated/pools/StagingBufferPool$StagingBuffer";
    private static final String KEY_AND_SIZE = "(Lnet/minecraft/resources/ResourceLocation;J)V";
    private static final String ELEMENT = "Lcom/mojang/blaze3d/vertex/VertexFormatElement;";
    private static final String DELTA_TRACKER = "Lnet/minecraft/client/DeltaTracker;";
    private static final String LEVEL_RENDER = "(" + DELTA_TRACKER + "ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;"
            + "Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";

    // What a call site in another package needs: public, and static or not as the instruction that uses the member.
    private static final List<String> STATIC = List.of("public", "static");
    private static final List<String> INSTANCE = List.of("public", "!static");
    // A @Shadow or @Accessor member: the mixin is merged into its class, only the kind of member matters.
    private static final List<String> OWN = List.of("!static");
    // Compiled into the mod as a number.
    private static final List<String> CONSTANT = List.of("static", "final");

    private static final List<Branch> BRANCHES = List.of(
            new Branch(ATTRIBUTE, null, List.of("vanilla.ShaderInstanceVelocityMixin")),
            new Branch(FRAME, ATTRIBUTE, List.of("vanilla.GameRendererFrameMixin", "vanilla.LevelRendererFrameMixin", "vanilla.VelocityHistoryHolderMixin")),
            new Branch(CPU_READERS, FRAME, List.of()),
            new Branch(ENTITY_KEYS, CPU_READERS, List.of()),
            new Branch(LIFETIME, CPU_READERS, List.of("vanilla.CpuCloseMixin")),
            new Branch(PARTICLE_KEYS, LIFETIME, List.of()),
            new Branch(AP_GPU, PARTICLE_KEYS, List.of()),
            new Branch(CPU_UPLOAD, LIFETIME, List.of("vanilla.CpuBuilderMixin", "vanilla.CpuVertexBufferMixin")),
            new Branch(CPU_ENTITY, CPU_UPLOAD, List.of("vanilla.CpuEntityMixin", "vanilla.CpuLayerAccessor")),
            new Branch("cpu-fishing-face", CPU_ENTITY, List.of("vanilla.CpuFishingHookFaceMixin")),
            new Branch("cpu-orb-face", CPU_ENTITY, List.of("vanilla.CpuExperienceOrbFaceMixin")),
            new Branch("cpu-dragon-face", CPU_ENTITY, List.of("vanilla.CpuDragonFireballFaceMixin")),
            new Branch(CPU_ITEMS, CPU_ENTITY, List.of("vanilla.CpuItemMixin")),
            new Branch(CPU_PARTS, CPU_ENTITY, List.of("vanilla.CpuPartMixin")),
            new Branch(PARTICLE_LAYOUT, CPU_UPLOAD, List.of()),
            new Branch(CPU_PARTICLE, PARTICLE_LAYOUT, List.of("vanilla.CpuParticleMixin")),
            new Branch(CPU_STORM, PARTICLE_LAYOUT, List.of("vanilla.CpuStormMixin")),
            new Branch(VELOCITY, ENTITY_KEYS, List.of("acceleratedrendering.ArDrawMixin", "acceleratedrendering.AcceleratedBufferBuilderVelocityMixin", "acceleratedrendering.LoadComputeShaderEventMixin",
                    "acceleratedrendering.MeshUploadingProgramDispatcherVelocityMixin", "acceleratedrendering.RingBuffersVelocityMixin",
                    "acceleratedrendering.TransformProgramDispatcherVelocityMixin", "acceleratedrendering.VertexArrayAccessor")),
            new Branch(MACRO_LOG, VELOCITY, List.of("iris.MacroLoadMixin")),
            new Branch(COVERAGE, VELOCITY, List.of("acceleratedrendering.CoverageBuilderMixin")),
            new Branch(ENTITY_OWNER, FRAME, List.of("vanilla.EntityRenderDispatcherOwnerMixin")),
            new Branch(BLOCK_ENTITY_OWNER, FRAME, List.of("vanilla.BlockEntityRenderDispatcherOwnerMixin")),
            new Branch(DECORATED_RENDERERS, VELOCITY, List.of("acceleratedrendering.DecoratedRendererAccessor", "acceleratedrendering.SheetedDecalTextureRendererAccessor")),
            new Branch(ITEM_STACKS, BLOCK_ENTITY_OWNER, List.of("acceleratedrendering.ItemLayerColorsAccessor")));

    private static final List<Hook> HOOKS = new ArrayList<>();

    static {
        // attribute: at_velocity is bound to its location in every program the game links
        mixin(ATTRIBUTE, "net/minecraft/client/renderer/ShaderInstance", "", "", List.of(), List.of(field("net/minecraft/client/renderer/ShaderInstance", "programId", "I")));
        mixin(ATTRIBUTE, "net/minecraft/client/renderer/ShaderInstance", "<init>",
                "(Lnet/minecraft/server/packs/resources/ResourceProvider;Lnet/minecraft/resources/ResourceLocation;Lcom/mojang/blaze3d/vertex/VertexFormat;)V",
                List.of(invoke("com/mojang/blaze3d/shaders/ProgramManager", "linkShader", "(Lcom/mojang/blaze3d/shaders/Shader;)V")), List.of());
        mixin(ATTRIBUTE, "net/minecraft/client/renderer/ShaderInstance", "close", "()V", List.of(), List.of());

        // A missing log boundary must never prevent registration on SR's event bus.
        mixin(MACRO_LOG, I + "Iris", "loadExternalShaderpack", "(Ljava/lang/String;)Z", List.of(), List.of());

        // frame: the frame of the game, and what is drawn by whom
        mixin(FRAME, "net/minecraft/client/renderer/GameRenderer", "render", "(" + DELTA_TRACKER + "Z)V",
                List.of(invoke("net/minecraft/client/renderer/GameRenderer", "renderLevel", "(" + DELTA_TRACKER + ")V")), List.of());
        mixin(FRAME, "net/minecraft/client/renderer/GameRenderer", "renderLevel", "(" + DELTA_TRACKER + ")V",
                List.of(invoke("net/minecraft/client/renderer/LevelRenderer", "renderLevel", LEVEL_RENDER)), List.of());
        mixin(FRAME, "net/minecraft/client/renderer/LevelRenderer", "renderLevel", LEVEL_RENDER, List.of(), List.of());
        mixin(FRAME, "net/minecraft/world/entity/Entity", "", "", List.of(), List.of());
        mixin(FRAME, "net/minecraft/world/level/block/entity/BlockEntity", "", "", List.of(), List.of());

        // velocity: the compute path of Accelerated Rendering
        mixin(VELOCITY, BUILDER, "", "", List.of(), List.of(field(BUILDER, "buffer", "L" + BUFFERS + ";"), field(BUILDER, "layout", "L" + LAYOUT + ";")));
        mixin(VELOCITY, BUILDER, "beginTransform", "(Lorg/joml/Matrix4f;Lorg/joml/Matrix3f;)V", List.of(), List.of());
        mixin(VELOCITY, BUILDER, "doRender", "(L" + RENDERER + ";Ljava/lang/Object;Lorg/joml/Matrix4f;Lorg/joml/Matrix3f;III)V", List.of(), List.of());
        mixin(VELOCITY, BUFFERS, "", "", List.of(), List.of(field(BUFFERS, "environment", "L" + A + "core/buffers/environments/IBufferEnvironment;"),
                field(BUFFERS, "vertexBuffer", "L" + A + "core/buffers/accelerated/pools/StagingBufferPool;"),
                field(BUFFERS, "vertexArray", "L" + A + "core/backends/VertexArray;"), field(BUFFERS, "builders", "Ljava/util/Map;"),
                field(BUFFERS, "sharingBuffer", "L" + MAPPED_BUFFER + ";")));
        mixin(VELOCITY, BUFFERS, "reset", "()V", List.of(), List.of());
        mixin(VELOCITY, BUFFERS, "bindTransformBuffers", "()V", List.of(), List.of());
        mixin(VELOCITY, BUFFERS, "bindDrawBuffers", "()V", List.of(), List.of());
        mixin(VELOCITY, BUFFERS, "delete", "()V", List.of(), List.of());
        Anchor programOverride = invoke(BUILDER, "getProgramOverride", "()L" + OVERRIDE + ";");
        mixin(VELOCITY, TRANSFORM_DISPATCHER, "dispatch", "(Ljava/util/Collection;)V", List.of(programOverride), List.of());
        mixin(VELOCITY, TRANSFORM_DISPATCHER, "dispatch", "(L" + BUILDER + ";L" + STAGING_BUFFER + ";L" + STAGING_BUFFER + ";JJJJ)I", List.of(programOverride), List.of());
        mixin(VELOCITY, UPLOADING_DISPATCHER, "dispatch", "(Ljava/util/Collection;L" + BUFFERS + ";)V",
                List.of(invoke(OVERRIDE, "uploading", "()L" + UPLOADING_OVERRIDE + ";")), List.of());
        mixin(VELOCITY, A + "core/programs/LoadComputeShaderEvent", "", "", List.of(), List.of(new Member("method", A + "core/programs/LoadComputeShaderEvent",
                "loadComputeShader", "(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/resources/ResourceLocation;[L" + BARRIER_FLAGS + ";)V", OWN)));
        mixin(VELOCITY, A + "core/programs/LoadComputeShaderEvent", "build", "()Ljava/util/Map;", List.of(), List.of());
        mixin(VELOCITY, A + "core/backends/VertexArray", "", "", List.of(), List.of(field(A + "core/backends/VertexArray", "vaoHandle", "I")));

        // velocity: what the code of the mod calls in Iris
        api(FRAME, I + "vertices/ImmediateState", new Member("field", I + "vertices/ImmediateState", "isRenderingLevel", "Z", STATIC));
        api(FRAME, I + "shadows/ShadowRenderingState", new Member("method", I + "shadows/ShadowRenderingState", "areShadowsCurrentlyBeingRendered", "()Z", STATIC));
        api(FRAME, HAND_RENDERER, new Member("field", HAND_RENDERER, "INSTANCE", "L" + HAND_RENDERER + ";", STATIC), method(HAND_RENDERER, "isActive", "()Z"));
        api(FRAME, IRIS_API, new Member("method", IRIS_API, "getInstance", "()L" + IRIS_API + ";", STATIC), method(IRIS_API, "isShaderPackInUse", "()Z"));
        api(VELOCITY, CAPTURED_STATE, new Member("field", CAPTURED_STATE, "INSTANCE", "L" + CAPTURED_STATE + ";", STATIC),
                method(CAPTURED_STATE, "getGbufferModelView", "()Lorg/joml/Matrix4fc;"));
        api(VELOCITY, I + "vertices/IrisVertexFormats", new Member("field", I + "vertices/IrisVertexFormats", "ENTITY", "Lcom/mojang/blaze3d/vertex/VertexFormat;", STATIC));

        // velocity: what the code of the mod calls in Accelerated Rendering
        api(VELOCITY, A + "features/entities/AcceleratedEntityShadowRenderer");
        api(VELOCITY, LAYOUT, method(LAYOUT, "getSize", "()J"), method(LAYOUT, "containsElement", "(" + ELEMENT + ")Z"),
                method(LAYOUT, "getElementOffset", "(" + ELEMENT + ")I"));
        // The size of a sharing entry is compiled into the mod, and the ring buffer set has to reserve that much.
        api(VELOCITY, BUILDER, new Member("field", BUILDER, "SHARING_SIZE", "J", CONSTANT), method(BUILDER, "getProgramOverride", "()L" + OVERRIDE + ";"));
        api(VELOCITY, BUFFERS, method(BUFFERS, "reserveSharing", "()J"), method(BUFFERS, "getSharing", "()I"));
        HOOKS.add(new Hook(VELOCITY, AR, "api", BUFFERS, "reserveSharing", "()J", List.of(new Anchor("LDC", "J", "", "112")), List.of()));
        api(VELOCITY, MAPPED_BUFFER, method(MAPPED_BUFFER, "getAddress", "()J"), method(MAPPED_BUFFER, "getPosition", "()J"), method(MAPPED_BUFFER, "addressAt", "(J)J"));
        api(VELOCITY, OVERRIDE, method(OVERRIDE, "overrideId", "()I"), method(OVERRIDE, "<init>", "(IL" + TRANSFORM_OVERRIDE + ";L" + UPLOADING_OVERRIDE + ";)V"),
                method(OVERRIDE, "getVaryingSize", "()J"), method(OVERRIDE, "getMeshInfoSize", "()J"), method(OVERRIDE, "uploading", "()L" + UPLOADING_OVERRIDE + ";"));
        api(VELOCITY, UPLOADING_OVERRIDE);
        api(VELOCITY, TRANSFORM_PROGRAM, method(TRANSFORM_PROGRAM, "<init>", KEY_AND_SIZE));
        api(VELOCITY, UPLOADING_PROGRAM, method(UPLOADING_PROGRAM, "<init>", KEY_AND_SIZE));
        api(VELOCITY, BARRIER_FLAGS, new Member("field", BARRIER_FLAGS, "SHADER_STORAGE", "L" + BARRIER_FLAGS + ";", STATIC));
        api(VELOCITY, A + "core/buffers/environments/IBufferEnvironment", method(A + "core/buffers/environments/IBufferEnvironment", "getLayout", "()L" + LAYOUT + ";"));
        api(VELOCITY, A + "core/buffers/accelerated/pools/StagingBufferPool",
                method(A + "core/buffers/accelerated/pools/StagingBufferPool", "getBuffer", "()L" + MUTABLE_BUFFER + ";"));
        api(VELOCITY, MUTABLE_BUFFER, method(MUTABLE_BUFFER, "<init>", "(JI)V"), method(MUTABLE_BUFFER, "getSize", "()J"), method(MUTABLE_BUFFER, "getBufferHandle", "()I"),
                method(MUTABLE_BUFFER, "resizeTo", "(J)V"), 
                method(MUTABLE_BUFFER, "delete", "()V"));

        // velocity: the two compute shaders of Accelerated Rendering the two of this mod are made from
        HOOKS.add(new Hook(VELOCITY, AR, "resource", AR, "assets/acceleratedrendering/shaders/compat/transform/iris_entity_vertex_transform_shader.compute",
                "e4b4eeace229c903d0c02634a987a6f780744fbaa324725192e91a36b3274ecf", List.of(), List.of()));
        HOOKS.add(new Hook(VELOCITY, AR, "resource", AR, "assets/acceleratedrendering/shaders/compat/uploading/iris_entity_mesh_uploading_shader.compute",
                "64a14941f81478f739c41b119b51ad3fdbae8d8621c6db159cc55360ce7f5952", List.of(), List.of()));

        String context = A + "core/buffers/accelerated/draw/pools/IDrawContextPool$IDrawContext";
        String source = A + "core/buffers/accelerated/AcceleratedBufferSource";
        String draw = "(Lcom/mojang/blaze3d/vertex/VertexFormat$Mode;)V";
        String layers = "(L" + A + "core/buffers/accelerated/layers/LayerDrawType;)V";
        mixin(VELOCITY, source, "", "", List.of(), List.of());
        site(VELOCITY, source, "drawBuffers", layers, invoke(BUFFERS, "bindDrawBuffers", "()V"),
                invoke("com/mojang/blaze3d/systems/RenderSystem", "getShader", "()Lnet/minecraft/client/renderer/ShaderInstance;"),
                invoke("net/minecraft/client/renderer/ShaderInstance", "apply", "()V"), invoke(context, "drawElements", draw));
        api(VELOCITY, context, method(context, "drawElements", draw));
        api(VELOCITY, BUILDER, method(BUILDER, "getBuffer", "()L" + BUFFERS + ";"));
        cpuHooks();

        Anchor reset = new Anchor("FIELD", BUILDER, "activeSharing", "I");
        mixin(COVERAGE, BUILDER, "endTransform", "()V", List.of(), List.of());
        mixin(COVERAGE, BUILDER, "addVertex", "(FFF)Lcom/mojang/blaze3d/vertex/VertexConsumer;", List.of(reset), List.of());
        mixin(COVERAGE, BUILDER, "addVertex", "(FFFIFFIIFFF)V", List.of(reset), List.of());
        api(COVERAGE, BUILDER, method(BUILDER, "getVertexCount", "()I"), method(BUILDER, "getMeshVertexCount", "()I"),
                method(BUILDER, "getRenderType", "()Lnet/minecraft/client/renderer/RenderType;"));

        // entity-owner, block-entity-owner: who is drawn
        mixin(ENTITY_OWNER, "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "render",
                "(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V", List.of(), List.of());
        mixin(BLOCK_ENTITY_OWNER, "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "render",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V", List.of(), List.of());

        // decorated-renderers: the renderer inside the wrappers Accelerated Rendering makes anew for every call
        String decorated = A + "core/buffers/accelerated/renderers/DecoratedRenderer";
        String decal = A + "core/buffers/accelerated/renderers/SheetedDecalTextureRenderer";
        mixin(DECORATED_RENDERERS, decorated, "", "", List.of(), List.of(field(decorated, "renderer", "L" + RENDERER + ";")));
        mixin(DECORATED_RENDERERS, decal, "", "", List.of(), List.of(field(decal, "renderer", "L" + RENDERER + ";")));

        // item-stacks: the stack an item model of a block entity is drawn for
        String colors = A + "features/items/colors/ItemLayerColors";
        mixin(ITEM_STACKS, colors, "", "", List.of(), List.of(field(colors, "itemStack", "Lnet/minecraft/world/item/ItemStack;")));
        api(ITEM_STACKS, ITEM_CONTEXT, method(ITEM_CONTEXT, "layerColors", "()L" + A + "features/items/colors/ILayerColors;"));
    }

    // Instruction sites checked before applying the bytecode edits / using a captured local.
    private static void site(String branch, String owner, String method, String desc, Anchor... anchors) {
        HOOKS.add(new Hook(branch, host(owner), "attribute", owner, method, desc, List.of(anchors), List.of()));
    }

    private static void cpuHooks() {
        String pipe = I + "pipeline/";
        String manager = pipe + "PipelineManager";
        String shaders = pipe + "ShaderRenderingPipeline";
        String map = pipe + "programs/ShaderMap";
        String key = pipe + "programs/ShaderKey";
        api(CPU_READERS, I + "Iris", new Member("method", I + "Iris", "getPipelineManager", "()L" + manager + ";", STATIC));
        api(CPU_READERS, manager, method(manager, "getPipelineNullable", "()L" + pipe + "WorldRenderingPipeline;"));
        api(CPU_READERS, shaders, method(shaders, "getShaderMap", "()L" + map + ";"));
        api(CPU_READERS, map, method(map, "getShader", "(L" + key + ";)Lnet/minecraft/client/renderer/ShaderInstance;"));
        for (String name : List.of("ENTITIES_CUTOUT_DIFFUSE", "ENTITIES_TRANSLUCENT", "ENTITIES_SOLID_DIFFUSE", "ENTITIES_SOLID",
                "ENTITIES_CUTOUT", "ENTITIES_ALPHA", "ENTITIES_EYES", "ENTITIES_EYES_TRANS", "BLOCK_ENTITY", "BLOCK_ENTITY_DIFFUSE", "BE_TRANSLUCENT")) {
            api(ENTITY_KEYS, key, new Member("field", key, name, "L" + key + ";", STATIC));
        }
        for (String name : List.of("PARTICLES", "PARTICLES_TRANS")) {
            api(PARTICLE_KEYS, key, new Member("field", key, name, "L" + key + ";", STATIC));
        }

        String system = "com/mojang/blaze3d/systems/RenderSystem";
        api(AP_GPU, system, new Member("method", system, "getModelViewMatrix", "()Lorg/joml/Matrix4f;", STATIC));
        String v = "com/mojang/blaze3d/vertex/";
        String bb = v + "BufferBuilder";
        String vb = v + "VertexBuffer";
        String vf = v + "VertexFormat";
        String mesh = v + "MeshData";
        String state = mesh + "$DrawState";
        String c = "net/minecraft/client/";
        mixin(CPU_UPLOAD, bb, "", "", List.of(), List.of(field(bb, "vertices", "I"), field(bb, "format", "L" + vf + ";"),
                field(bb, "mode", "L" + vf + "$Mode;")));
        site(CPU_ENTITY, bb, "beginVertex", "()J", new Anchor("FIELD", bb, "vertices", "I"));
        mixin(CPU_UPLOAD, bb, "build", "()L" + mesh + ";", List.of(), List.of());
        mixin(CPU_UPLOAD, vb, "", "", List.of(), List.of(field(vb, "arrayObjectId", "I")));
        site(CPU_UPLOAD, vb, "upload", "(L" + mesh + ";)V", invoke(vb, "isInvalid", "()Z"));
        api(CPU_UPLOAD, vb, method(vb, "isInvalid", "()Z"));
        mixin(CPU_UPLOAD, vb, "close", "()V", List.of(), List.of());
        site(CPU_UPLOAD, vb, "_drawWithShader", "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;L" + c + "renderer/ShaderInstance;)V",
                invoke(vb, "draw", "()V"));
        mixin(LIFETIME, c + "renderer/GameRenderer", "close", "()V", List.of(), List.of());
        mixin(LIFETIME, c + "renderer/GameRenderer", "resetData", "()V", List.of(), List.of());
        api(CPU_UPLOAD, mesh, method(mesh, "drawState", "()L" + state + ";"), method(mesh, "vertexBuffer", "()Ljava/nio/ByteBuffer;"));
        api(CPU_UPLOAD, state, method(state, "format", "()L" + vf + ";"), method(state, "vertexCount", "()I"));
        api(CPU_UPLOAD, vf, method(vf, "getVertexSize", "()I"), method(vf, "getElementAttributeNames", "()Ljava/util/List;"));
        mixin(CPU_ENTITY, c + "renderer/RenderType", "draw", "(L" + mesh + ";)V", List.of(), List.of());
        String shard = c + "renderer/RenderStateShard";
        mixin(CPU_ENTITY, shard, "", "", List.of(), List.of(field(shard, "name", "Ljava/lang/String;")));
        String part = c + "model/geom/ModelPart";
        String compile = "(L" + v + "PoseStack$Pose;L" + v + "VertexConsumer;III)V";
        mixin(CPU_PARTS, part, "", "", List.of(), List.of());
        site(CPU_PARTS, part, "render", "(L" + v + "PoseStack;L" + v + "VertexConsumer;III)V", invoke(part, "compile", compile));
        mixin("cpu-fishing-face", "net/minecraft/client/renderer/entity/FishingHookRenderer", "render",
                "(Lnet/minecraft/world/entity/projectile/FishingHook;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
                List.of(invoke("net/minecraft/client/renderer/entity/FishingHookRenderer", "vertex", "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;IFIII)V")), List.of());
        mixin("cpu-orb-face", "net/minecraft/client/renderer/entity/ExperienceOrbRenderer", "render",
                "(Lnet/minecraft/world/entity/ExperienceOrb;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
                List.of(invoke("net/minecraft/client/renderer/entity/ExperienceOrbRenderer", "vertex", "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;FFIIIFFI)V")), List.of());
        mixin("cpu-dragon-face", "net/minecraft/client/renderer/entity/DragonFireballRenderer", "render",
                "(Lnet/minecraft/world/entity/projectile/DragonFireball;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
                List.of(invoke("net/minecraft/client/renderer/entity/DragonFireballRenderer", "vertex", "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;IFIII)V")), List.of());
        String items = c + "renderer/entity/ItemRenderer";
        mixin(CPU_ITEMS, items, "render", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;ZL"
                + v + "PoseStack;L" + c + "renderer/MultiBufferSource;IIL" + c + "resources/model/BakedModel;)V", List.of(), List.of());
        String block = "net/minecraft/world/level/block/entity/BlockEntity";
        String pos = "net/minecraft/core/BlockPos";
        api(CPU_ENTITY, block, method(block, "getBlockPos", "()L" + pos + ";"));
        api(CPU_ENTITY, pos, method(pos, "getX", "()I"), method(pos, "getY", "()I"), method(pos, "getZ", "()I"));
        String defaults = v + "DefaultVertexFormat";
        api(PARTICLE_LAYOUT, defaults, new Member("field", defaults, "PARTICLE", "L" + vf + ";", STATIC));
        api(PARTICLE_LAYOUT, c + "particle/Particle", method(c + "particle/Particle", "getRenderType", "()L" + c + "particle/ParticleRenderType;"));
        mixin(CPU_PARTICLE, c + "particle/ParticleEngine", "", "", List.of(), List.of());
        site(CPU_PARTICLE, c + "particle/ParticleEngine", "render",
                "(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
                invoke(c + "particle/Particle", "render", "(L" + v + "VertexConsumer;L" + c + "Camera;F)V"));
    }

    private VelocityLinkage() {
    }

    private static String host(String owner) {
        return owner.startsWith(A) ? AR : owner.startsWith(I) ? IRIS : MINECRAFT;
    }

    private static Anchor invoke(String owner, String name, String desc) {
        return new Anchor("INVOKE", owner, name, desc);
    }

    private static Member field(String owner, String name, String desc) {
        return new Member("field", owner, name, desc, OWN);
    }

    private static Member method(String owner, String name, String desc) {
        return new Member("method", owner, name, desc, INSTANCE);
    }

    private static void mixin(String branch, String owner, String method, String desc, List<Anchor> anchors, List<Member> members) {
        HOOKS.add(new Hook(branch, host(owner), "mixin", owner, method, desc, anchors, members));
    }

    private static void api(String branch, String owner, Member... members) {
        HOOKS.add(new Hook(branch, host(owner), "api", owner, "", "", List.of(), List.of(members)));
    }

    public static List<Hook> hooks() {
        return List.copyOf(HOOKS);
    }

    static final String API = "io/homo/irisapi/IrisAPI";
    static final String EVENT = "io/homo/irisapi/MacroRegistrationEvent";
    static final String CONFIG = "io/homo/superresolution/common/config/SuperResolutionConfig";
    static final String ENABLED = "isIrisExtensionEnabledAtStartup";

    // Optional hosts are checked on their merged target or at mod construction.
    public static List<Hook> manifestHooks() {
        List<Hook> all = new ArrayList<>(HOOKS);
        all.add(new Hook(CPU_STORM, "particlestorm", "mixin", ParticleSite.STORM_MANAGER, "", "",
                List.of(), List.of()));
        all.add(new Hook("macro", "super_resolution", "api", API, "", "", List.of(), List.of(
                new Member("field", API, "EVENT_BUS", "Lnet/neoforged/bus/api/IEventBus;", List.of("public", "static")))));
        all.add(new Hook("macro", "super_resolution", "event", EVENT, "", "", List.of(), List.of(
                new Member("method", EVENT, "registerMacro", "(Ljava/lang/String;Ljava/lang/String;)V", List.of("public", "!static")))));
        all.add(new Hook("macro", "super_resolution", "api", CONFIG, "", "", List.of(), List.of(
                new Member("method", CONFIG, ENABLED, "()Z", List.of("public", "static")))));
        return List.copyOf(all);
    }

    public static List<Branch> branches() {
        return BRANCHES;
    }

    /** The branch of a mixin, by its name in the mixin config ("vanilla.GameRendererFrameMixin"), or null. */
    public static String branchOf(String mixin) {
        for (Branch branch : BRANCHES) {
            if (branch.mixins().contains(mixin)) {
                return branch.name();
            }
        }
        return null;
    }

    /** True for the classes the code references of the mod are compared with (verify.py). */
    public static boolean covers(String internalName) {
        return internalName.startsWith(I) || internalName.startsWith(A);
    }

    /** Checks every hook; a branch is applied when all its hooks are there and the branch it needs is applied. */
    public static Result check(Classes classes, Resources resources) {
        return check(classes, resources, null);
    }

    public static Result check(Classes classes, Resources resources, java.util.concurrent.Callable<String> particleOverride) {
        Set<String> warnings = new LinkedHashSet<>();
        Set<String> failed = new HashSet<>();
        int unavailable = 0;
        for (Hook hook : HOOKS) {
            List<String> missing;
            try {
                missing = missing(hook, classes, resources);
            } catch (Exception | LinkageError unreadable) {
                missing = List.of("unreadable " + unreadable.getClass().getSimpleName());
            }
            if (!missing.isEmpty()) {
                unavailable++;
                failed.add(hook.branch());
                for (String what : missing) {
                    warnings.add("[" + ADDON + "] hook unavailable: " + hook.branch() + " -> " + hook.where() + " (" + what + ")");
                }
            }
        }
        if (particleOverride != null && !failed.contains(CPU_PARTICLE)) {
            String reason;
            try {
                reason = particleOverride.call();
            } catch (Exception | LinkageError unreadable) {
                reason = "unreadable " + unreadable.getClass().getSimpleName();
            }
            if (reason != null) {
                failed.add(CPU_PARTICLE);
                unavailable++;
                warnings.add("[" + ADDON + "] hook unavailable: " + CPU_PARTICLE + " -> " + ParticleSite.AP + "#render (" + reason + ")");
            }
        }
        Set<String> applied = new LinkedHashSet<>();
        Map<String, String> backedOff = new LinkedHashMap<>();
        for (Branch branch : BRANCHES) {
            if (failed.contains(branch.name())) {
                backedOff.put(branch.name(), "hook unavailable");
            } else if (PARTICLE_LAYOUT.equals(branch.name()) && !applied.contains(PARTICLE_KEYS)) {
                backedOff.put(branch.name(), "needs " + PARTICLE_KEYS);
            } else if (CPU_ENTITY.equals(branch.name()) && !applied.contains(ENTITY_KEYS)) {
                backedOff.put(branch.name(), "needs " + ENTITY_KEYS);
            } else if (branch.requires() != null && !applied.contains(branch.requires())) {
                backedOff.put(branch.name(), "needs " + branch.requires());
            } else {
                applied.add(branch.name());
            }
        }
        return new Result(List.copyOf(warnings), applied, backedOff, HOOKS.size(), unavailable);
    }

    /** What of the hook is not there, each as the WARN line names it; empty when it is all there. */
    public static List<String> missing(Hook hook, Classes classes, Resources resources) throws Exception {
        List<String> missing = new ArrayList<>();
        if (hook.kind().equals("resource")) {
            byte[] bytes = resources.get(hook.owner(), hook.method());
            if (bytes == null) {
                missing.add("missing");
            } else {
                String found = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                if (!found.equals(hook.desc())) {
                    missing.add("sha256 " + found + " != " + hook.desc());
                }
            }
            return missing;
        }
        ClassNode owner = classes.get(hook.owner());
        if (owner == null) {
            missing.add("class " + hook.owner());
            return missing;
        }
        if (!hook.method().isEmpty()) {
            MethodNode method = declared(owner, hook.method(), hook.desc());
            if (method == null) {
                missing.add("method " + hook.owner() + "#" + hook.method() + " " + hook.desc());
            } else {
                for (Anchor anchor : hook.anchors()) {
                    // The same matcher handles direct invokes, merged redirects and operation bridges.
                    boolean present = CPU_PARTICLE.equals(hook.branch()) && "attribute".equals(hook.kind())
                            ? ParticleSite.present(owner) : contains(method, anchor);
                    if (!present) {
                        missing.add(anchor.toString());
                    }
                }
                if (MACRO_LOG.equals(hook.branch()) && (method.access & Opcodes.ACC_STATIC) == 0)
                    missing.add("expected static shader pack loader");
                if (missing.isEmpty() && hook.branch().endsWith("-face")) {
                    Anchor corner = hook.anchors().getFirst();
                    int count = 0;
                    for (AbstractInsnNode n : method.instructions) {
                        if (n instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                                && corner.owner().equals(call.owner) && corner.name().equals(call.name)
                                && corner.desc().equals(call.desc)) count++;
                    }
                    if (count != 4) missing.add("expected four ordered vertex calls");
                }
                if (missing.isEmpty() && hook.method().equals("drawBuffers") && hook.kind().equals("attribute")
                        && DrawSites.locals(owner.name, method, hook.anchors()) == null) {
                    missing.add("unproven Buffers or ShaderInstance local at drawElements");
                }
            }
        }
        for (Member member : hook.members()) {
            int state = state(member, classes);
            if (state != PRESENT) {
                // A member that is there without the modifiers the mod needs is named with them.
                missing.add(state == ABSENT ? member.toString() : member + " " + String.join(" ", member.access()));
            }
        }
        return missing;
    }

    private static boolean contains(MethodNode method, Anchor anchor) {
        for (AbstractInsnNode insn : method.instructions) {
            switch (anchor.type()) {
                case "INVOKE" -> {
                    if (insn instanceof MethodInsnNode call && call.owner.equals(anchor.owner()) && call.name.equals(anchor.name()) && call.desc.equals(anchor.desc())) {
                        return true;
                    }
                }
                case "FIELD" -> {
                    if (insn instanceof FieldInsnNode access && access.owner.equals(anchor.owner()) && access.name.equals(anchor.name())
                            && (!("activeSharing".equals(anchor.name()) || "vertices".equals(anchor.name())) || access.getOpcode() == Opcodes.PUTFIELD)
                            && access.desc.equals(anchor.desc())) {
                        return true;
                    }
                }
                case "LDC" -> {
                    if (insn instanceof LdcInsnNode constant && constantType(constant.cst).equals(anchor.owner()) && String.valueOf(constant.cst).equals(anchor.desc())) {
                        return true;
                    }
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }

    private static String constantType(Object value) {
        return value instanceof Integer ? "I" : value instanceof Long ? "J" : value instanceof Float ? "F" : value instanceof Double ? "D"
                : value instanceof String ? "java/lang/String" : "java/lang/Class";
    }

    private static final Map<String, Integer> FLAGS = Map.of("public", Opcodes.ACC_PUBLIC, "private", Opcodes.ACC_PRIVATE, "protected", Opcodes.ACC_PROTECTED,
            "static", Opcodes.ACC_STATIC, "final", Opcodes.ACC_FINAL);

    private static final int ABSENT = 0;
    private static final int OTHER_ACCESS = 1;
    private static final int PRESENT = 2;

    private static int state(Member member, Classes classes) throws Exception {
        ClassNode owner = classes.get(member.owner());
        if (owner == null) {
            return ABSENT;
        }
        int access;
        if (member.kind().equals("field")) {
            FieldNode field = field(owner, member, classes, new HashSet<>());
            if (field == null) {
                return ABSENT;
            }
            access = field.access;
        } else {
            MethodNode method = member.name().equals("<init>") ? declared(owner, member.name(), member.desc()) : method(owner, member, classes, new HashSet<>());
            if (method == null) {
                return ABSENT;
            }
            access = method.access;
        }
        for (String flag : member.access()) {
            boolean set = (access & FLAGS.get(flag.replace("!", ""))) != 0;
            if (set == flag.startsWith("!")) {
                return OTHER_ACCESS;
            }
        }
        return PRESENT;
    }

    private static MethodNode declared(ClassNode node, String name, String desc) {
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    // The way the Java VM looks a member up: in the class, then in what it extends and implements.
    private static MethodNode method(ClassNode node, Member member, Classes classes, Set<String> seen) throws Exception {
        MethodNode found = declared(node, member.name(), member.desc());
        if (found != null) {
            return found;
        }
        for (ClassNode parent : parents(node, classes, seen)) {
            found = method(parent, member, classes, seen);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static FieldNode field(ClassNode node, Member member, Classes classes, Set<String> seen) throws Exception {
        for (FieldNode field : node.fields) {
            if (field.name.equals(member.name()) && field.desc.equals(member.desc())) {
                return field;
            }
        }
        for (ClassNode parent : parents(node, classes, seen)) {
            FieldNode found = field(parent, member, classes, seen);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static List<ClassNode> parents(ClassNode node, Classes classes, Set<String> seen) throws Exception {
        List<ClassNode> parents = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (node.superName != null) {
            names.add(node.superName);
        }
        if (node.interfaces != null) {
            names.addAll(node.interfaces);
        }
        for (String name : names) {
            // Nothing the mod uses is declared in a class of the Java runtime.
            if (name.startsWith("java/") || !seen.add(name)) {
                continue;
            }
            ClassNode parent = classes.get(name);
            if (parent != null) {
                parents.add(parent);
            }
        }
        return parents;
    }
}
