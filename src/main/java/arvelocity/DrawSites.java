// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;
import static org.objectweb.asm.Opcodes.*;
import static arvelocity.VelocityLinkage.*;

/**
 * Bracket the original invocation in the merged method. Unlike a redirect this
 * neither claims the instruction nor substitutes a second call to its target.
 * Require the original operands and an actual, reachable pair of callbacks.
 */
final class DrawSites {
    private DrawSites() {}
    private static final String MOTION = "arvelocity/CpuMotion", AR = "arvelocity/ArDraw";
    private static final String REF = "Ljava/lang/Object;";

    private static AbstractInsnNode producer(SourceValue value) {
        return value != null && value.insns.size() == 1 ? value.insns.iterator().next() : null;
    }

    private static Frame<SourceValue> at(MethodNode m, Frame<SourceValue>[] frames, AbstractInsnNode n) {
        int i = m.instructions.indexOf(n);
        return i >= 0 ? frames[i] : null;
    }

    private static int captured(MethodNode m, Frame<SourceValue>[] frames, MethodInsnNode use, MethodInsnNode draw,
                                MethodInsnNode shader, String type) {
        Frame<SourceValue> u = at(m, frames, use), d = at(m, frames, draw);
        if (u == null || d == null || u.getStackSize() == 0
                || !(producer(u.getStack(u.getStackSize() - 1)) instanceof VarInsnNode load)
                || load.getOpcode() != ALOAD) return -1;
        // Prove the same unique definition reaches both use and draw. Debug
        // local names and slot numbers are not part of the contract.
        AbstractInsnNode store = producer(u.getLocal(load.var));
        if (store == null || store.getOpcode() != ASTORE || store != producer(d.getLocal(load.var))) return -1;
        Frame<SourceValue> definition = at(m, frames, store);
        if (definition == null || definition.getStackSize() == 0) return -1;
        AbstractInsnNode value = producer(definition.getStack(definition.getStackSize() - 1));
        if (shader != null) return value == shader ? load.var : -1;
        return value instanceof TypeInsnNode cast && cast.getOpcode() == CHECKCAST && type.equals(cast.desc) ? load.var : -1;
    }

    private static MethodInsnNode unique(MethodNode m, Anchor a) {
        MethodInsnNode found = null;
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(a.owner()) && call.name.equals(a.name())
                    && call.desc.equals(a.desc())) {
                if (found != null) return null;
                found = call;
            }
        }
        return found;
    }

    // The hook table lists bind, getShader, apply, draw, in that order.
    static int[] locals(String owner, MethodNode m, List<Anchor> anchors) {
        MethodInsnNode bind = unique(m, anchors.get(0)), shader = unique(m, anchors.get(1));
        MethodInsnNode apply = unique(m, anchors.get(2)), draw = unique(m, anchors.get(3));
        if (bind == null || shader == null || apply == null || draw == null
                || bind.getOpcode() != INVOKEVIRTUAL || shader.getOpcode() != INVOKESTATIC
                || apply.getOpcode() != INVOKEVIRTUAL || draw.getOpcode() != INVOKEINTERFACE
                || m.instructions.indexOf(bind) >= m.instructions.indexOf(shader)
                || m.instructions.indexOf(shader) >= m.instructions.indexOf(apply)
                || m.instructions.indexOf(apply) >= m.instructions.indexOf(draw)) return null;
        try {
            var frames = new Analyzer<>(new SourceInterpreter()).analyze(owner, m);
            int ring = captured(m, frames, bind, draw, null, bind.owner);
            int program = captured(m, frames, apply, draw, shader, apply.owner);
            return ring >= 0 && program >= 0 && ring != program ? new int[]{ring, program} : null;
        } catch (AnalyzerException | RuntimeException invalid) {
            return null;
        }
    }

    private static Hook hook(String owner, String branch) {
        for (Hook h : hooks()) {
            if (h.kind().equals("attribute") && h.owner().equals(owner) && h.branch().equals(branch)
                    && !h.method().equals("upload")) return h;
        }
        return null;
    }

    private static MethodNode body(ClassNode target, Hook h) {
        if (h != null) for (MethodNode m : target.methods) {
            if (m.name.equals(h.method()) && m.desc.equals(h.desc())
                    && (m.access & (ACC_STATIC | ACC_NATIVE | ACC_ABSTRACT)) == 0) return m;
        }
        return null;
    }

    private static MethodInsnNode call(String owner, String name, String desc) {
        return new MethodInsnNode(INVOKESTATIC, owner, name, desc, false);
    }

    private static InsnList after(String branch, int local, boolean success) {
        InsnList out = new InsnList();
        if (branch.equals(VELOCITY)) {
            out.add(new VarInsnNode(ALOAD, local));
            out.add(call(AR, "leave", "(L" + AR + ";)V"));
        } else if (branch.equals(CPU_PARTS)) {
            out.add(new VarInsnNode(ALOAD, local));
            out.add(call(MOTION, "part", "(" + REF + ")" + REF));
            out.add(new InsnNode(POP));
        } else {
            out.add(new VarInsnNode(ILOAD, local));
            out.add(new InsnNode(success ? ICONST_1 : ICONST_0));
            out.add(call(MOTION, "done", "(IZ)V"));
        }
        return out;
    }

    private static boolean insert(MethodNode m, Hook h) {
        String branch = h.branch();
        MethodInsnNode draw = unique(m, h.anchors().getLast());
        if (draw == null) return false;
        if (m.maxLocals >= 65534) return false;
        int local = m.maxLocals;
        InsnList enter = new InsnList();
        if (branch.equals(VELOCITY)) {
            int[] slots = locals(h.owner(), m, h.anchors());
            if (slots == null) return false;
            enter.add(new VarInsnNode(ALOAD, slots[0]));
            enter.add(new VarInsnNode(ALOAD, slots[1]));
            enter.add(call(AR, "enter", "(" + REF + REF + ")L" + AR + ";"));
            enter.add(new VarInsnNode(ASTORE, local));
        } else if (branch.equals(CPU_PARTS)) {
            if (draw.getOpcode() != INVOKEVIRTUAL && draw.getOpcode() != INVOKESPECIAL) return false;
            enter.add(new VarInsnNode(ALOAD, 0));
            enter.add(call(MOTION, "part", "(" + REF + ")" + REF));
            enter.add(new VarInsnNode(ASTORE, local));
        } else {
            if (draw.getOpcode() != INVOKEVIRTUAL) return false;
            enter.add(new InsnNode(DUP)); // retain the actual VertexBuffer receiver
            enter.add(new InsnNode(DUP));
            enter.add(new FieldInsnNode(GETFIELD, h.owner(), "arrayObjectId", "I"));
            enter.add(new VarInsnNode(ALOAD, 1));
            enter.add(new VarInsnNode(ALOAD, 3));
            enter.add(call(MOTION, "bind", "(" + REF + "ILorg/joml/Matrix4f;" + REF + ")I"));
            enter.add(new VarInsnNode(ISTORE, local));
        }
        m.maxLocals++;
        LabelNode start = new LabelNode(), end = new LabelNode(), handler = new LabelNode(), resume = new LabelNode();
        enter.add(start);
        InsnList tail = new InsnList();
        tail.add(end);
        m.instructions.insertBefore(draw, enter);
        tail.add(after(branch, local, true));
        tail.add(new JumpInsnNode(GOTO, resume));
        tail.add(handler);
        tail.add(after(branch, local, false)); // throwable remains on the stack
        tail.add(new InsnNode(ATHROW));
        tail.add(resume);
        m.instructions.insert(draw, tail);
        m.tryCatchBlocks.add(0, new TryCatchBlockNode(start, end, handler, null));
        return true;
    }

    private static boolean callback(AbstractInsnNode n, String owner, String name) {
        return n instanceof MethodInsnNode c && c.getOpcode() == INVOKESTATIC && c.owner.equals(owner) && c.name.equals(name);
    }

    static boolean installed(ClassNode target, String branch) {
        Hook h = hook(target.name, branch);
        MethodNode m = body(target, h);
        if (m == null) return false;
        String owner = branch.equals(VELOCITY) ? AR : MOTION;
        String open = switch (branch) {
            case VELOCITY -> "enter";
            case CPU_PARTS -> "part";
            default -> "bind";
        };
        String close = switch (branch) {
            case VELOCITY -> "leave";
            case CPU_PARTS -> "part";
            default -> "done";
        };
        if (m.tryCatchBlocks.isEmpty()) return false;
        var block = m.tryCatchBlocks.getFirst();
        if (block.type != null) return false;
        AbstractInsnNode site = unique(m, h.anchors().getLast());
        if (site == null || m.instructions.indexOf(block.start) >= m.instructions.indexOf(site)
                || m.instructions.indexOf(block.end) <= m.instructions.indexOf(site)) return false;
        boolean before = false, normal = false, exceptional = false;
        int phase = 0;
        for (AbstractInsnNode n : m.instructions) {
            if (n == block.start) phase = 1;
            if (n == block.end) phase = 2;
            if (n == block.handler) phase = 3;
            if (phase == 0 && callback(n, owner, open)) before = true;
            if (phase == 2 && callback(n, owner, close)) normal = true;
            if (phase == 3 && callback(n, owner, close)) exceptional = true;
        }
        return before && normal && exceptional;
    }

    /** Compute all frames and inspect both exits on a private copy. Publish the changes together. */
    static boolean install(ClassNode target, String branch) {
        Hook h = hook(target.name, branch);
        MethodNode original = body(target, h);
        if (original == null) return false;
        MethodNode copy = new MethodNode(original.access, original.name, original.desc, null, null);
        original.accept(copy);
        if (!insert(copy, h)) return false;
        var writer = new VertexSites.Frames();
        writer.visit(target.version, target.access, target.name, null, target.superName, null);
        copy.accept(writer);
        writer.visitEnd();
        ClassNode staged = new ClassNode();
        new ClassReader(writer.toByteArray()).accept(staged, ClassReader.EXPAND_FRAMES);
        if (!installed(staged, branch)) return false;
        MethodNode done = staged.methods.getFirst();
        original.instructions = done.instructions;
        original.tryCatchBlocks = done.tryCatchBlocks;
        original.localVariables = done.localVariables;
        original.visibleLocalVariableAnnotations = done.visibleLocalVariableAnnotations;
        original.invisibleLocalVariableAnnotations = done.invisibleLocalVariableAnnotations;
        original.maxLocals = done.maxLocals;
        original.maxStack = done.maxStack;
        return installed(target, branch);
    }
}
