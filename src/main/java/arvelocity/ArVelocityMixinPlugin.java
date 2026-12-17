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

import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.MixinService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The switch of the mod. Without Accelerated Rendering and Iris, or with -Darvelocity.disable=true, no mixin
 * is applied and nothing else of this mod ever runs. Otherwise the hooks of every branch (VelocityLinkage) are
 * checked first, from class and resource bytes: a branch whose hooks are all there is applied silently, one that
 * misses a hook, or needs a branch that backs off, is not applied at all and leaves its part of Accelerated
 * Rendering and the game as it is. Every missing hook is named in one WARN line; the result is one INFO line.
 */
public class ArVelocityMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("ar_velocity");

    private static final String AR_MOD_ID = "acceleratedrendering";

    private String mixinPackage = "";
    private boolean apply;
    static boolean velocityReady;
    static volatile int cpuMask;
    static boolean coverageReady;
    static volatile boolean drawReady, apReady;
    private DrawRoutes routes = new DrawRoutes(Set.of());

    @Override
    public void onLoad(String mixinPackage) {
        this.mixinPackage = mixinPackage + ".";
        boolean disabled = Boolean.getBoolean("arvelocity.disable");
        boolean acceleratedRendering = isLoaded(AR_MOD_ID);
        boolean iris = isLoaded("iris");
        apply = !disabled && acceleratedRendering && iris;
        if (!apply) {
            LOGGER.info("ar_velocity: no mixin is applied (-Darvelocity.disable: {}, Accelerated Rendering present: {}, Iris present: {})",
                    disabled, acceleratedRendering, iris);
            return;
        }
        // Run the provider inside the individual hook checks, including resolution of the service.
        Map<String, Optional<ClassNode>> read = new HashMap<>();
        VelocityLinkage.Result result = VelocityLinkage.check(name -> {
            Optional<ClassNode> node = read.get(name);
            if (node == null) {
                try {
                    IClassBytecodeProvider provider = MixinService.getService().getBytecodeProvider();
                    node = Optional.ofNullable(provider.getClassNode(name));
                } catch (ClassNotFoundException e) {
                    node = Optional.empty();
                }
                read.put(name, node);
            }
            return node.orElse(null);
        }, ArVelocityMixinPlugin::resource, ArVelocityMixinPlugin::particleOverride);
        for (String warning : result.warnings()) {
            LOGGER.warn(warning);
        }
        routes = new DrawRoutes(result.applied());
        refresh();
        LOGGER.info(result.summary());
    }

    private void refresh() {
        // The SR macro can be requested before the first AR class is defined.
        velocityReady = routes.accepts(VelocityLinkage.VELOCITY);
        coverageReady = routes.accepts(VelocityLinkage.COVERAGE) && Boolean.getBoolean("arvelocity.coverage");
        drawReady = routes.live(VelocityLinkage.VELOCITY);
        apReady = routes.accepts(VelocityLinkage.AP_GPU);
        cpuMask = routes.cpuMask();
    }

    private static String particleOverride() throws Exception {
        if (!isLoaded("asyncparticles")) return null;
        byte[] bytes = resource("asyncparticles", ParticleSite.AP + ".class");
        if (bytes != null) {
            ClassNode node = new ClassNode();
            new org.objectweb.asm.ClassReader(bytes).accept(node, org.objectweb.asm.ClassReader.SKIP_DEBUG);
            if (ParticleSite.present(node)) return null;
        }
        return "missing unique Particle.render";
    }

    private static boolean isLoaded(String modId) {
        return LoadingModList.get().getModFileById(modId) != null;
    }

    /** A resource of an installed mod, read from its mod file; null when there is none. */
    private static byte[] resource(String modId, String path) throws Exception {
        ModFileInfo file = LoadingModList.get().getModFileById(modId);
        Path found = file == null ? null : file.getFile().findResource(path.split("/"));
        return found == null || !Files.isRegularFile(found) ? null : Files.readAllBytes(found);
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!apply) {
            return false;
        }
        String mixin = mixinClassName.startsWith(mixinPackage) ? mixinClassName.substring(mixinPackage.length()) : mixinClassName;
        String branch = VelocityLinkage.branchOf(mixin);
        return branch != null && routes.accepts(branch)
                && (!VelocityLinkage.COVERAGE.equals(branch) || coverageReady);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        String branch;
        boolean draw = true;
        if (mixinClassName.endsWith(".CpuVertexBufferMixin")) branch = VelocityLinkage.CPU_UPLOAD;
        else if (mixinClassName.endsWith(".CpuPartMixin")) branch = VelocityLinkage.CPU_PARTS;
        else if (mixinClassName.endsWith(".ArDrawMixin")) branch = VelocityLinkage.VELOCITY;
        else if (mixinClassName.endsWith(".CpuParticleMixin")) {
            branch = VelocityLinkage.CPU_PARTICLE;
            draw = false;
        } else if (mixinClassName.endsWith(".CpuStormMixin")) {
            branch = VelocityLinkage.CPU_STORM;
            draw = false;
        } else if (mixinClassName.endsWith(".CpuBuilderMixin")) {
            branch = VelocityLinkage.CPU_ENTITY;
            draw = false;
        } else return;
        if (!routes.accepts(branch)) return;
        try {
            if (draw) {
                if (branch.equals(VelocityLinkage.CPU_UPLOAD) && !VertexSites.upload(targetClass)) {
                    routes.reject(branch, targetClassName, "missing final upload", LOGGER::warn);
                    return;
                }
                if (routes.install(targetClass, branch, LOGGER::warn) && routes.confirm(targetClass, branch, LOGGER::warn))
                    LOGGER.info("ar_velocity: verified draw scope {} in {}", branch, targetClassName);
            } else if (branch.equals(VelocityLinkage.CPU_PARTICLE) || branch.equals(VelocityLinkage.CPU_STORM)) {
                if (routes.installParticles(targetClass, branch, LOGGER::warn))
                    LOGGER.info("ar_velocity: installed {} in {} (postApply)", branch, targetClassName);
            } else if (!VertexSites.writes(targetClass)) {
                routes.reject(branch, targetClassName, "missing final instruction", LOGGER::warn);
            }
        } catch (RuntimeException | LinkageError e) {
            routes.reject(branch, targetClassName, e.getClass().getSimpleName(), LOGGER::warn);
        } finally {
            refresh();
        }
    }
}
