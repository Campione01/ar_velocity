package arvelocity;

import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

import static org.lwjgl.opengl.GL45C.*;

/** Render-thread particle history and sidecars. All GL objects are created lazily. */
final class ParticleCompute implements ParticleBackend {
    private static final int PARTICLE_BYTES = 4 * 3 * Float.BYTES;
    private static final int HISTORY_BYTES = 16 * Float.BYTES;
    private static final int GROUP_SIZE = 64;
    private static final int BINDINGS = 5;
    private static final String SHADER = "/assets/ar_velocity/particle_motion.comp";

    private Buffer previous = new Buffer(), current = new Buffer();
    private final Buffer pairs = new Buffer(), positions = new Buffer();
    private final ArrayList<Buffer> velocities = new ArrayList<>();
    private final ParticleCoverage counters = Coverage.ENABLED ? new ParticleCoverage() : null;
    private float offsetX, offsetY, offsetZ;
    private int previousCount, currentCount;
    private String initStage = "init";
    private int program, maxGroups;
    private long maxBytes;
    private final float[] matrix = new float[16];
    private final int[] saved = new int[BINDINGS];
    private final long[] offsets = new long[BINDINGS], sizes = new long[BINDINGS];

    @Override
    public void advance() {
        if (Coverage.ENABLED) counters.collect();
        Buffer spare = previous;
        previous = current;
        current = spare;
        previousCount = currentCount;
        currentCount = 0;
    }

    @Override public void origin(double x, double y, double z) {
        // Subtract in double precision before converting a frozen TF origin to float.
        offsetX = (float) (x - VelocityContext.cameraX());
        offsetY = (float) (y - VelocityContext.cameraY());
        offsetZ = (float) (z - VelocityContext.cameraZ());
    }

    @Override public void rewind(int base) { currentCount = base; }

    @Override public void coverage(CpuHistory.Batch b) {
        counters.submit(b, pairs.name);
    }

    @Override
    public int compute(int vbo, int count, Matrix4fc view, IntBuffer indices, int base, int slot,
                       ByteBuffer cpuPositions, ByteBuffer cpuVelocity) {
        boolean cpu = vbo == 0;
        long bytes = (long) count * PARTICLE_BYTES;
        long inputBytes = cpu ? bytes : (long) count * 4 * 44;
        long historyBytes = ((long) base + count) * HISTORY_BYTES;
        if (count <= 0 || base < currentCount || slot < 0 || !indices.isDirect() || indices.remaining() != count
                || (cpu && (!cpuPositions.isDirect() || cpuPositions.remaining() != bytes
                || !cpuVelocity.isDirect() || cpuVelocity.remaining() != bytes))) {
            throw new IllegalArgumentException("Invalid particle batch");
        }
        if (program == 0) {
            try {
                init();
            } catch (RuntimeException | LinkageError failure) {
                throw new InitFailure(initStage, failure);
            }
        }
        int groups = (count - 1) / GROUP_SIZE + 1;
        if (groups > maxGroups || inputBytes > maxBytes || historyBytes > maxBytes) {
            throw new IllegalStateException("Particle batch exceeds compute limits");
        }
        if (!cpu && (!glIsBuffer(vbo) || glGetNamedBufferParameteri64(vbo, GL_BUFFER_SIZE) < inputBytes)) {
            throw new IllegalStateException("Missing or short particle vertex buffer");
        }

        // Prior shader stores must be visible to buffer copies, CPU updates and this dispatch.
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
        previous.reserve(HISTORY_BYTES, 0, maxBytes); // A bound block even on the first frame.
        current.reserve(historyBytes, (long) currentCount * HISTORY_BYTES, maxBytes);
        pairs.reserve((long) count * Integer.BYTES, 0, maxBytes);
        glNamedBufferSubData(pairs.name, 0L, indices);
        while (velocities.size() <= slot) velocities.add(new Buffer());
        Buffer output = velocities.get(slot);
        output.reserve(bytes, 0, maxBytes);
        if (cpu) {
            positions.reserve(bytes, 0, maxBytes);
            vbo = positions.name;
            glNamedBufferSubData(vbo, 0L, cpuPositions);
            glNamedBufferSubData(output.name, 0L, cpuVelocity);
        }

        glProgramUniform4ui(program, 0, count, base, cpu ? 3 : 11, previousCount);
        glProgramUniformMatrix4fv(program, 1, false, view.get(matrix));
        glProgramUniform4f(program, 2, VelocityContext.cameraDx(), VelocityContext.cameraDy(),
                VelocityContext.cameraDz(), VelocityHistory.MAX_JUMP * VelocityHistory.MAX_JUMP);
        glProgramUniform3f(program, 3, cpu ? 0 : offsetX, cpu ? 0 : offsetY, cpu ? 0 : offsetZ);
        glProgramUniform1i(program, 4, Coverage.ENABLED && cpu ? 1 : 0);
        dispatch(vbo, inputBytes, output.name, groups);
        currentCount = base + count;
        return output.name;
    }

    private void dispatch(int vbo, long inputBytes, int output, int groups) {
        int active = glGetInteger(GL_CURRENT_PROGRAM);
        if (active != 0 && glGetProgrami(active, GL_DELETE_STATUS) != GL_FALSE) {
            throw new IllegalStateException("Cannot restore a program pending deletion");
        }
        int generic = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        for (int i = 0; i < BINDINGS; i++) {
            saved[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
            if (saved[i] != 0) {
                offsets[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i);
                sizes[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i);
            }
        }
        Throwable first = null;
        try {
            glUseProgram(program);
            // The borrowed allocation may be larger than the maximum block. Bind only live vertices.
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, vbo, 0L, inputBytes);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, pairs.name);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, previous.name);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, current.name);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 4, output);
            glDispatchCompute(groups, 1, 1);
            glMemoryBarrier(GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
        } catch (RuntimeException | Error failure) {
            first = failure;
        } finally {
            for (int i = 0; i < BINDINGS; i++) {
                try {
                    if (saved[i] == 0 || sizes[i] == 0) {
                        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, saved[i]);
                    } else {
                        glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, saved[i], offsets[i], sizes[i]);
                    }
                } catch (RuntimeException | Error failure) {
                    first = CpuBinding.remember(first, failure);
                }
            }
            // Indexed bind calls also replace the generic binding.
            try {
                glBindBuffer(GL_SHADER_STORAGE_BUFFER, generic);
            } catch (RuntimeException | Error failure) {
                first = CpuBinding.remember(first, failure);
            }
            try {
                glUseProgram(active);
            } catch (RuntimeException | Error failure) {
                first = CpuBinding.remember(first, failure);
            }
        }
        CpuBinding.rethrow(first);
    }

    private void init() {
        var caps = GL.getCapabilities();
        if (!(caps.OpenGL45 || (caps.OpenGL44 && caps.GL_ARB_direct_state_access))
                || glGetInteger(GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS) < BINDINGS
                || glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS) < BINDINGS) {
            throw new IllegalStateException("Particle compute unavailable");
        }
        maxGroups = glGetIntegeri(GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0);
        // GLSL indexes the scalar arrays with 32-bit unsigned word indices.
        maxBytes = Math.min(glGetInteger64(GL_MAX_SHADER_STORAGE_BLOCK_SIZE), (1L << 32) * Float.BYTES);
        String source;
        try (var stream = ParticleCompute.class.getResourceAsStream(SHADER)) {
            if (stream == null) throw new IllegalStateException("Missing " + SHADER);
            source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        initStage = "compile";
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        if (shader == 0) throw new IllegalStateException("Cannot create particle compute shader");
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
                throw new IllegalStateException(glGetShaderInfoLog(shader));
            }
            initStage = "link";
            int linked = glCreateProgram();
            if (linked == 0) throw new IllegalStateException("Cannot create particle compute program");
            try {
                glAttachShader(linked, shader);
                glLinkProgram(linked);
                if (glGetProgrami(linked, GL_LINK_STATUS) == GL_FALSE) {
                    throw new IllegalStateException(glGetProgramInfoLog(linked));
                }
                glDetachShader(linked, shader);
                program = linked;
            } finally {
                if (program == 0) glDeleteProgram(linked);
            }
        } finally {
            glDeleteShader(shader);
        }
    }

    @Override
    public void close() {
        if (Coverage.ENABLED) counters.close();
        previous.close();
        current.close();
        positions.close();
        pairs.close();
        for (Buffer output : velocities) output.close();
        velocities.clear();
        if (program != 0) glDeleteProgram(program);
        program = previousCount = currentCount = 0;
    }

    private static final class Buffer {
        private int name;
        private long capacity;

        void reserve(long needed, long keep, long limit) {
            if (needed <= capacity) return;
            long grown = Math.max(needed, Math.min(limit, capacity * 2));
            int replacement = glCreateBuffers();
            if (replacement == 0) throw new IllegalStateException("Cannot create particle buffer");
            try {
                glNamedBufferData(replacement, grown, GL_DYNAMIC_COPY);
                if (glGetNamedBufferParameteri64(replacement, GL_BUFFER_SIZE) != grown) {
                    throw new IllegalStateException("Cannot allocate particle buffer");
                }
                if (keep != 0) glCopyNamedBufferSubData(name, replacement, 0L, 0L, keep);
            } catch (RuntimeException | Error failure) {
                glDeleteBuffers(replacement);
                throw failure;
            }
            if (name != 0) glDeleteBuffers(name);
            name = replacement;
            capacity = grown;
        }

        void close() {
            if (name != 0) glDeleteBuffers(name);
            name = 0;
            capacity = 0;
        }
    }
}
