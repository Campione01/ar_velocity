// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.util.ArrayList;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Apply after the host mixins. Native bulk writers and vanilla both advance vertices. */
public final class VertexSites {
    private VertexSites() {}
    private static final String V = "com/mojang/blaze3d/vertex/";
    private static final String MOTION = "arvelocity/CpuMotion";
    private static final String FORMAT = "L" + V + "VertexFormat;";
    private static final String ARMED = "arvelocity$needsQueue";

    // Never ask ClassWriter to load a game class while that class may be transforming.
    // If a foreign writer needs a hierarchy lookup, back off before changing the target.
    static final class Frames extends ClassWriter {
        Frames() { super(COMPUTE_FRAMES); }

        @Override protected String getCommonSuperClass(String a, String b) {
            if ("java/lang/Object".equals(a) || "java/lang/Object".equals(b)) return "java/lang/Object";
            throw new IllegalStateException("unresolved writer frame");
        }
    }

    private static boolean countWrite(String owner, AbstractInsnNode i) {
        return i instanceof FieldInsnNode f && f.getOpcode() == Opcodes.PUTFIELD && f.owner.equals(owner)
                && f.name.equals("vertices") && f.desc.equals("I");
    }

    private static void guard(String owner, MethodNode writer) {
        for (AbstractInsnNode i : writer.instructions.toArray()) {
            if (!countWrite(owner, i)) continue;
            // Both paths preserve [..., actual receiver, count], even in a static bulk writer.
            LabelNode write = new LabelNode();
            InsnList code = new InsnList();
            code.add(new InsnNode(Opcodes.DUP2));
            code.add(new InsnNode(Opcodes.POP));
            code.add(new FieldInsnNode(Opcodes.GETFIELD, owner, ARMED, "Z"));
            code.add(new JumpInsnNode(Opcodes.IFEQ, write));
            code.add(new InsnNode(Opcodes.DUP2));
            code.add(new InsnNode(Opcodes.POP));
            code.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "arvelocity/CpuCounts", "arvelocity$writing", "()V", true));
            code.add(write);
            writer.instructions.insertBefore(i, code);
        }
    }

    static boolean writes(ClassNode builder) {
        if (builder.fields.stream().noneMatch(f -> ARMED.equals(f.name) && "Z".equals(f.desc)
                && (f.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == 0)) return false;
        MethodNode constructor = null;
        var writers = new ArrayList<MethodNode>();
        boolean ordinary = false;
        for (MethodNode m : builder.methods) {
            if ("<init>".equals(m.name)) {
                if (constructor != null) return false;
                for (AbstractInsnNode i : m.instructions) {
                    if (i instanceof MethodInsnNode call && MOTION.equals(call.owner)
                            && "trackBuilder".equals(call.name)) return false;
                    if (i.getOpcode() == Opcodes.RETURN) constructor = m;
                }
                continue;
            }
            for (AbstractInsnNode i : m.instructions) {
                if (!countWrite(builder.name, i)) continue;
                writers.add(m);
                if (m.name.equals("beginVertex") && m.desc.equals("()J")) ordinary = true;
                break;
            }
        }
        if (constructor == null || !ordinary) return false;

        // The join at PUTFIELD has a non-empty stack. Compute frames on copies first,
        // retaining the host MethodNodes and their mixin metadata on installation.
        Frames frames = new Frames();
        frames.visit(builder.version, builder.access, builder.name, null, builder.superName, null);
        for (MethodNode source : writers) {
            MethodNode copy = new MethodNode(source.access, source.name, source.desc, null, null);
            source.accept(copy);
            guard(builder.name, copy);
            copy.accept(frames);
        }
        frames.visitEnd();
        ClassNode staged = new ClassNode();
        new ClassReader(frames.toByteArray()).accept(staged, ClassReader.EXPAND_FRAMES);
        for (int j = 0; j < writers.size(); ++j) {
            MethodNode m = writers.get(j), patched = staged.methods.get(j);
            m.instructions = patched.instructions;
            m.tryCatchBlocks = patched.tryCatchBlocks;
            m.localVariables = patched.localVariables;
            m.visibleLocalVariableAnnotations = patched.visibleLocalVariableAnnotations;
            m.invisibleLocalVariableAnnotations = patched.invisibleLocalVariableAnnotations;
            m.maxStack = patched.maxStack;
            m.maxLocals = patched.maxLocals;
        }
        for (AbstractInsnNode i : constructor.instructions.toArray()) {
            if (i.getOpcode() != Opcodes.RETURN) continue;
            InsnList decide = new InsnList();
            decide.add(new VarInsnNode(Opcodes.ALOAD, 0));
            decide.add(new VarInsnNode(Opcodes.ALOAD, 0));
            decide.add(new FieldInsnNode(Opcodes.GETFIELD, builder.name, "format", FORMAT));
            decide.add(new MethodInsnNode(Opcodes.INVOKESTATIC, MOTION, "trackBuilder", "(" + FORMAT + ")Z", false));
            decide.add(new FieldInsnNode(Opcodes.PUTFIELD, builder.name, ARMED, "Z"));
            constructor.instructions.insertBefore(i, decide);
        }
        constructor.maxStack += 2;
        return true;
    }

    static boolean upload(ClassNode buffer) {
        for (MethodNode m : buffer.methods) {
            if (!m.name.equals("upload") || !m.desc.equals("(L" + V + "MeshData;)V")
                    || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            InsnList begin = new InsnList();
            begin.add(new VarInsnNode(Opcodes.ALOAD, 0));
            begin.add(new MethodInsnNode(Opcodes.INVOKESTATIC, MOTION, "invalidate", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(begin);
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i.getOpcode() != Opcodes.RETURN) continue;
                InsnList end = new InsnList();
                end.add(new VarInsnNode(Opcodes.ALOAD, 0));
                end.add(new VarInsnNode(Opcodes.ALOAD, 1));
                end.add(new MethodInsnNode(Opcodes.INVOKESTATIC, MOTION, "uploaded",
                        "(L" + V + "VertexBuffer;L" + V + "MeshData;)V", false));
                m.instructions.insertBefore(i, end);
            }
            m.maxStack = Math.max(2, m.maxStack);
            return true;
        }
        return false;
    }
}
