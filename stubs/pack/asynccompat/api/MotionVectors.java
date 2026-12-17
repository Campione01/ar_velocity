// This compile-only stub covers the v1 API used by AR Velocity, with the real API supplied by another mod and these classes excluded from the jar.
package pack.asynccompat.api;

import java.util.List;

public final class MotionVectors {
    public static final int CORNERS = 4;
    public static final int VERTEX_BYTES = 44;
    public static final long UNKNOWN = 0L;

    public static Subscription subscribe(int version, Listener listener) {
        throw new UnsupportedOperationException();
    }

    public static long id(Object particle) {
        throw new UnsupportedOperationException();
    }

    public interface Listener {
        default void published(Slot slot) { throw new UnsupportedOperationException(); }
        default void completed(Output output) { throw new UnsupportedOperationException(); }
        default Binding beforeDraw(Draw draw) { throw new UnsupportedOperationException(); }
        default void drawn(Draw draw) { throw new UnsupportedOperationException(); }
        default void changed(Change change) { throw new UnsupportedOperationException(); }
    }

    public interface Binding {
        void restore();
    }

    public interface Subscription extends AutoCloseable {
        @Override void close();
    }

    public record Slot(Object renderer, long generation, boolean storm) {}

    public record Output(Slot source, long generation, int vbo, int vao, int totalCount,
                         List<Range> ranges, View view, float partialTick) {}

    public record View(Object camera, double x, double y, double z) {}

    public record Range(Layer source, int targetOffset) {
        public int count() { throw new UnsupportedOperationException(); }
    }

    public static final class Layer {
        public Object layer() { throw new UnsupportedOperationException(); }
        public long idAt(int index) { throw new UnsupportedOperationException(); }
    }

    public record Draw(Output output, Object shader, int program, int vao, Object layer,
                       int baseCount, int count, int baseVertex, int indexCount) {
        public boolean color() { throw new UnsupportedOperationException(); }
    }

    public record Change(Object renderer, Event event, Slot slot) {}

    public enum Event { RESIZE, RESET, CLOSE, MAPPING_FAILURE, FROZEN, EMPTY }
}
