// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;
import org.objectweb.asm.tree.ClassNode;
import static arvelocity.VelocityLinkage.*;

/** The preflight only decides which mixins may run. Activate data production
 * after verifying the actual merged draw method and its normal/exceptional exits. */
final class DrawRoutes {
    private final Set<String> eligible;
    private final Set<String> installed = new LinkedHashSet<>();

    DrawRoutes(Set<String> accepted) {
        eligible = new LinkedHashSet<>(accepted);
    }

    boolean accepts(String branch) { return eligible.contains(branch); }
    boolean live(String branch) { return accepts(branch) && installed.contains(branch); }

    int cpuMask() {
        if (!live(CPU_UPLOAD)) return 0;
        return (accepts(CPU_ENTITY) ? 1 : 0) | (live(CPU_PARTICLE) || live(CPU_STORM) ? 2 : 0);
    }

    void reject(String branch, String target, String reason, Consumer<String> warn) {
        if (!eligible.remove(branch)) return;
        for (Branch b : branches()) {
            if (b.requires() != null && !eligible.contains(b.requires())) eligible.remove(b.name());
        }
        installed.retainAll(eligible);
        warn.accept("[ar_velocity] hook unavailable: " + branch + " -> " + target + " (" + reason + ")");
    }

    // A raw vanilla or AP preflight is never evidence of the merged particle loop.
    boolean installParticles(ClassNode target, String branch, Consumer<String> warn) {
        if (!accepts(branch)) return false;
        if (CPU_STORM.equals(branch) ? ParticleSite.applyStorm(target) : ParticleSite.apply(target)) {
            installed.add(branch);
            return true;
        }
        reject(branch, target.name.replace('/', '.'), "missing or ambiguous final particle draw", warn);
        return false;
    }

    boolean install(ClassNode target, String branch, Consumer<String> warn) {
        if (!accepts(branch)) return false;
        String reason = "draw scope missing or ambiguous";
        try {
            if (DrawSites.install(target, branch)) {
                installed.add(branch);
                return true;
            }
        } catch (RuntimeException | LinkageError e) {
            reason = e.getClass().getSimpleName();
        }
        reject(branch, target.name, reason, warn);
        return false;
    }

    boolean confirm(ClassNode target, String branch, Consumer<String> warn) {
        if (!live(branch)) return false;
        if (DrawSites.installed(target, branch)) return true;
        reject(branch, target.name, "final draw scope missing", warn);
        return false;
    }
}
