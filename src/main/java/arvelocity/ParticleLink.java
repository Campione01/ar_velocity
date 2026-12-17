package arvelocity;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Render-thread boundary. Only the adapter, loaded after the check, links against AP types. */
final class ParticleLink {
    private static final String API = "pack.asynccompat.api.MotionVectors";
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private final ClassLoader loader;
    private final String adapter;
    private final Consumer<String> warn;
    private ParticlePort port;
    private boolean failed;
    private String hook;

    ParticleLink() {
        this(ParticleLink.class.getClassLoader(), "arvelocity.ParticleAdapter", line -> ArVelocity.LOGGER.warn(line));
    }

    ParticleLink(ClassLoader loader, String adapter, Consumer<String> warn) {
        this.loader = loader;
        this.adapter = adapter;
        this.warn = warn;
    }

    ParticlePort update(boolean hasParticleReader) {
        // Never unsubscribe from inside a provider callback. The next selection
        // (including end of view) retires the entire broken compute service.
        if (!hasParticleReader || port != null && port.failed()) {
            close();
        } else if (port == null && !failed) {
            try {
                checkApi();
                hook = adapter + "#connect";
                var connect = LOOKUP.findStatic(Class.forName(adapter, false, loader), "connect",
                        MethodType.methodType(ParticlePort.class));
                // subscribe(1, ...) negotiates the interface. No mod or VERSION equality check.
                hook = API + "#subscribe";
                port = Objects.requireNonNull((ParticlePort) connect.invokeExact());
            } catch (Throwable failure) {
                if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
                unavailable(failure);
            }
        }
        return port;
    }

    void close() {
        ParticlePort old = port;
        port = null;
        if (old == null) return;
        if (old.failed()) failed = true;
        try {
            old.close();
        } catch (RuntimeException | LinkageError failure) {
            hook = API + "$Subscription#close";
            unavailable(failure);
        }
    }

    private void unavailable(Throwable failure) {
        failed = true;
        warn.accept("[ar_velocity] hook unavailable: ap-gpu -> " + hook.replace('.', '/')
                + " (" + failure.getClass().getSimpleName() + ")");
    }

    private Class<?> type(String suffix, boolean isInterface) throws ClassNotFoundException {
        hook = API + suffix;
        Class<?> type = Class.forName(hook, false, loader);
        if (type.isInterface() != isInterface) throw new IncompatibleClassChangeError();
        return type;
    }

    private void method(Class<?> owner, String name, Class<?> result, Class<?>... arguments)
            throws ReflectiveOperationException {
        hook = owner.getName() + "#" + name;
        LOOKUP.findVirtual(owner, name, MethodType.methodType(result, arguments));
    }

    private void getters(Class<?> owner, Class<?> result, String... names) throws ReflectiveOperationException {
        for (String name : names) method(owner, name, result);
    }

    private void checkApi() throws Throwable {
        Class<?> api = type("", false);
        Class<?> listener = type("$Listener", true);
        Class<?> binding = type("$Binding", true);
        Class<?> subscription = type("$Subscription", true);
        Class<?> slot = type("$Slot", false);
        Class<?> output = type("$Output", false);
        Class<?> view = type("$View", false);
        Class<?> range = type("$Range", false);
        Class<?> layer = type("$Layer", false);
        Class<?> draw = type("$Draw", false);
        Class<?> change = type("$Change", false);
        Class<?> event = type("$Event", false);
        if (!event.isEnum()) throw new IncompatibleClassChangeError();

        hook = API + "#subscribe";
        LOOKUP.findStatic(api, "subscribe", MethodType.methodType(subscription, int.class, listener));
        hook = API + "#id";
        LOOKUP.findStatic(api, "id", MethodType.methodType(long.class, Object.class));
        method(listener, "published", void.class, slot);
        method(listener, "completed", void.class, output);
        method(listener, "beforeDraw", binding, draw);
        method(listener, "drawn", void.class, draw);
        method(listener, "changed", void.class, change);
        method(binding, "restore", void.class);
        method(subscription, "close", void.class);

        getters(slot, Object.class, "renderer");
        getters(slot, long.class, "generation");
        getters(slot, boolean.class, "storm");
        getters(output, slot, "source");
        getters(output, long.class, "generation");
        getters(output, int.class, "vbo", "vao", "totalCount");
        getters(output, List.class, "ranges");
        getters(output, view, "view");
        getters(output, float.class, "partialTick");
        getters(view, Object.class, "camera");
        getters(view, double.class, "x", "y", "z");
        getters(range, layer, "source");
        getters(range, int.class, "targetOffset", "count");
        getters(layer, Object.class, "layer");
        getters(layer, int.class, "count");
        method(layer, "idAt", long.class, int.class);
        getters(draw, output, "output");
        getters(draw, Object.class, "shader", "layer");
        getters(draw, int.class, "program", "vao", "baseCount", "count", "baseVertex", "indexCount");
        getters(draw, boolean.class, "color");
        getters(change, Object.class, "renderer");
        getters(change, event, "event");
        getters(change, slot, "slot");
        for (String name : List.of("RESIZE", "RESET", "CLOSE", "MAPPING_FAILURE", "FROZEN", "EMPTY")) {
            hook = event.getName() + "#" + name;
            LOOKUP.findStaticGetter(event, name, event);
        }

        // Read the installed layout. javac would inline these constants in the adapter.
        hook = API + "#CORNERS";
        if ((int) LOOKUP.findStaticGetter(api, "CORNERS", int.class).invokeExact() != 4)
            throw new IncompatibleClassChangeError();
        hook = API + "#VERTEX_BYTES";
        if ((int) LOOKUP.findStaticGetter(api, "VERTEX_BYTES", int.class).invokeExact() != 44)
            throw new IncompatibleClassChangeError();
        hook = API + "#UNKNOWN";
        if ((long) LOOKUP.findStaticGetter(api, "UNKNOWN", long.class).invokeExact() != 0L)
            throw new IncompatibleClassChangeError();
    }
}
