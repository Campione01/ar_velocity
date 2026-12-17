package arvelocity;

import java.util.ArrayList;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import static org.objectweb.asm.Opcodes.*;

/** Runs on the final ParticleEngine body, including an optional AsyncParticles overwrite. */
public final class ParticleSite {
    static final String AP = "neoforge/fun/qu_an/minecraft/asyncparticles/client/mixin/neoforge/core/particle/render/MixinParticleEngine_Render";
    private static final String ENGINE_RENDER = "(Lnet/minecraft/client/renderer/LightTexture;"
            + "Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;"
            + "Ljava/util/function/Predicate;)V";
    private static final String PARTICLE_RENDER = "(Lcom/mojang/blaze3d/vertex/VertexConsumer;"
            + "Lnet/minecraft/client/Camera;F)V";
    static final String STORM_MANAGER = "org/mesdag/particlestorm/particle/MolangParticleManager";
    private static final String STORM_INSTANCE = "org/mesdag/particlestorm/particle/MolangParticleInstance";
    private static final String STORM_INTERFACE = "org/mesdag/particlestorm/api/IMolangParticleInstance";
    private static final String PARTICLE = "net/minecraft/client/particle/Particle";
    private static final String CONSUMER = "Lcom/mojang/blaze3d/vertex/VertexConsumer;";
    private static final String DECORATE = "(" + CONSUMER + "L" + PARTICLE + ";)" + CONSUMER;
    private static final String OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;";
    private static final String ARGS = "(L" + PARTICLE + ";" + CONSUMER + "Lnet/minecraft/client/Camera;F";
    private static final String HANDLER = ARGS + ")V", WRAPPER = ARGS + OPERATION + ")V";
    private static final String MOTION = "arvelocity/CpuMotion";

    private ParticleSite() {}

    public static boolean present(ClassNode target) {
        return scan(target, false, false);
    }

    public static boolean apply(ClassNode target) {
        return scan(target, true, false);
    }

    // Follow the engine's own handlers and LambdaMetafactory implementation handles.
    // Never scan an unrelated helper just because its name contains "render".
    private static void enqueue(ClassNode owner, ArrayList<MethodNode> work, String name, String desc) {
        for (MethodNode method : owner.methods) {
            if (name.equals(method.name) && desc.equals(method.desc)) {
                if (!work.contains(method)) work.add(method);
                return;
            }
        }
    }

    public static boolean applyStorm(ClassNode target) {
        return target != null && STORM_MANAGER.equals(target.name) && scan(target, true, true);
    }

    private static boolean draw(MethodInsnNode call, boolean storm) {
        if (!"render".equals(call.name) || !PARTICLE_RENDER.equals(call.desc)) return false;
        if (call.getOpcode() == INVOKEVIRTUAL && !call.itf)
            return PARTICLE.equals(call.owner) || storm && (STORM_INSTANCE.equals(call.owner)
                    || "net/minecraft/client/particle/TextureSheetParticle".equals(call.owner));
        return storm && call.getOpcode() == INVOKEINTERFACE && call.itf && STORM_INTERFACE.equals(call.owner);
    }

    private static boolean scan(ClassNode target, boolean patch, boolean storm) {
        if (target == null) return false;
        ArrayList<MethodNode> work = new ArrayList<>();
        if (storm) {
            for (MethodNode method : target.methods) {
                if ("renderParticles".equals(method.name)
                        && (method.access & (ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE | ACC_BRIDGE)) == 0)
                    work.add(method);
            }
        } else enqueue(target, work, "render", ENGINE_RENDER);
        if (work.isEmpty()) return false;
        MethodNode root = work.getFirst();
        if ((root.access & (ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE)) != 0) return false;

        // Each class is visited only during transformation. A bridge may be private,
        // static, synthetic or renamed. The descriptor of the final invoke is fixed.
        MethodNode body = null;
        MethodInsnNode site = null;
        for (int index = 0; index < work.size(); ++index) {
            MethodNode method = work.get(index);
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy
                        && "java/lang/invoke/LambdaMetafactory".equals(indy.bsm.getOwner())) {
                    for (Object arg : indy.bsmArgs)
                        if (arg instanceof Handle impl && target.name.equals(impl.getOwner()))
                            enqueue(target, work, impl.getName(), impl.getDesc());
                }
                if (!(insn instanceof MethodInsnNode call)) continue;
                if (target.name.equals(call.owner)) enqueue(target, work, call.name, call.desc);
                if (MOTION.equals(call.owner)
                        && ("startParticle".equals(call.name) || "particle".equals(call.name))) return false;
                if (!draw(call, storm)) continue;
                if (site != null) return false;
                site = call;
                body = method;
            }
        }
        if (site == null || body.maxLocals > 65535 - 5) return false;
        // A consumer decorator can hide the actual BufferBuilder. Keep the original
        // pair of operands only if the same basic block ends in the particle call.
        MethodInsnNode decorate = null, outer = null;
        for (AbstractInsnNode insn : root.instructions) {
            if (!(insn instanceof MethodInsnNode call) || !target.name.equals(call.owner)
                    || !DECORATE.equals(call.desc)) continue;
            MethodInsnNode end = endOfDraw(target.name, call, site);
            if (end == null) continue;
            if (decorate != null) return false;
            decorate = call;
            outer = end;
        }
        if (decorate != null && (root.maxLocals > 65535 - (root == body ? 8 : 3)
                || root.maxStack > 65533)) return false;
        if (patch) {
            if (decorate != null) captureBuilder(root, decorate, outer);
            instrument(body, site);
        }
        return true;
    }

    private static MethodInsnNode endOfDraw(String owner, MethodInsnNode start, MethodInsnNode site) {
        for (AbstractInsnNode n = start.getNext(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode call) {
                if (call == site) return site;
                if (owner.equals(call.owner) && (HANDLER.equals(call.desc) || WRAPPER.equals(call.desc))) return call;
                return null;
            }
            if (n instanceof InvokeDynamicInsnNode indy && indy.desc.endsWith(")" + OPERATION)) continue;
            // Never carry temporary locals through another control-flow edge or stack map.
            if (n.getOpcode() != ALOAD && n.getOpcode() != FLOAD && n.getOpcode() != ASTORE
                    && n.getOpcode() != FSTORE && n.getOpcode() != POP) return null;
        }
        return null;
    }

    private static void captureBuilder(MethodNode root, MethodInsnNode decorate, MethodInsnNode outer) {
        int raw = root.maxLocals, particle = raw + 1, start = raw + 2;
        InsnList save = new InsnList();
        save.add(new InsnNode(DUP2));
        save.add(new VarInsnNode(ASTORE, particle));
        save.add(new VarInsnNode(ASTORE, raw));
        root.instructions.insertBefore(decorate, save);
        InsnList before = new InsnList();
        before.add(new InsnNode(DUP));
        before.add(new VarInsnNode(ALOAD, raw));
        before.add(new MethodInsnNode(INVOKESTATIC, MOTION, "startDecorated",
                "(Ljava/lang/Object;Ljava/lang/Object;)I", false));
        before.add(new VarInsnNode(ISTORE, start));
        root.instructions.insert(decorate, before);
        InsnList after = new InsnList();
        after.add(new VarInsnNode(ALOAD, raw));
        after.add(new VarInsnNode(ALOAD, particle));
        after.add(new VarInsnNode(ILOAD, start));
        after.add(new MethodInsnNode(INVOKESTATIC, MOTION, "particle",
                "(Ljava/lang/Object;Ljava/lang/Object;I)V", false));
        root.instructions.insert(outer, after);
        root.maxLocals += 3;
        root.maxStack += 2;
    }

    private static void instrument(MethodNode method, MethodInsnNode site) {
        // Capture the actual operands, including AP's per-particle partial tick. The two
        // renderers use different slots and may have already evaluated arbitrary expressions.
        int particle = method.maxLocals, consumer = particle + 1, camera = particle + 2;
        int partial = particle + 3, start = particle + 4;
        InsnList before = new InsnList();
        before.add(new VarInsnNode(FSTORE, partial));
        before.add(new VarInsnNode(ASTORE, camera));
        before.add(new VarInsnNode(ASTORE, consumer));
        before.add(new VarInsnNode(ASTORE, particle));
        before.add(new VarInsnNode(ALOAD, consumer));
        before.add(new MethodInsnNode(INVOKESTATIC, MOTION, "startParticle", "(Ljava/lang/Object;)I", false));
        before.add(new VarInsnNode(ISTORE, start));
        before.add(new VarInsnNode(ALOAD, particle));
        before.add(new VarInsnNode(ALOAD, consumer));
        before.add(new VarInsnNode(ALOAD, camera));
        before.add(new VarInsnNode(FLOAD, partial));

        // Only normal fallthrough records a span. Leave the invoke, handlers and all labels
        // intact. Neither sequence exceeds the four stack slots used by the original call.
        InsnList after = new InsnList();
        after.add(new VarInsnNode(ALOAD, consumer));
        after.add(new VarInsnNode(ALOAD, particle));
        after.add(new VarInsnNode(ILOAD, start));
        after.add(new MethodInsnNode(INVOKESTATIC, MOTION, "particle",
                "(Ljava/lang/Object;Ljava/lang/Object;I)V", false));
        method.instructions.insertBefore(site, before);
        method.instructions.insert(site, after);
        method.maxLocals += 5;
    }
}
