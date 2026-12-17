package arvelocity;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;

public final class VelocityMacro {
    private static final String NAME = "SR_IRIS_EXT_VELOCITY";

    // Iris and SR build several independent lists per pack. Only the log belongs to the load.
    private static final AtomicBoolean logPending = new AtomicBoolean();

    private VelocityMacro() {
    }

    public static void beginPackLoad() {
        logPending.set(true);
    }

    public static void endPackLoad() {
        logPending.set(false);
    }

    static void install(ClassLoader loader, Consumer<String> info, Consumer<String> warn) {
        String hook = VelocityLinkage.API + "#EVENT_BUS";
        try {
            var lookup = MethodHandles.lookup();
            Class<?> api = loader.loadClass(VelocityLinkage.API.replace('/', '.'));
            var busField = lookup.findStaticGetter(api, "EVENT_BUS", IEventBus.class);
            hook = VelocityLinkage.EVENT + "#registerMacro";
            var event = loader.loadClass(VelocityLinkage.EVENT.replace('/', '.')).asSubclass(Event.class);
            var register = lookup.findVirtual(event, "registerMacro", MethodType.methodType(void.class, String.class, String.class));
            hook = VelocityLinkage.CONFIG + "#" + VelocityLinkage.ENABLED;
            Class<?> config = loader.loadClass(VelocityLinkage.CONFIG.replace('/', '.'));
            var enabled = lookup.findStatic(config, VelocityLinkage.ENABLED, MethodType.methodType(boolean.class));
            hook = VelocityLinkage.API + "#EVENT_BUS";
            IEventBus bus = (IEventBus) busField.invokeExact();
            bus.addListener(event, e -> {
                try {
                    // Use the same startup decision as SR, even if our listener runs first.
                    if ((boolean) enabled.invokeExact()) return;
                    register.invoke(e, NAME, "1");
                    if (logPending.getAndSet(false)) {
                        info.accept("ar_velocity: registered SR_IRIS_EXT_VELOCITY=1");
                    }
                } catch (Throwable failure) {
                    unavailable(warn, "MacroRegistrationEvent", failure);
                }
            });
        } catch (Throwable failure) {
            unavailable(warn, hook, failure);
        }
    }

    private static void unavailable(Consumer<String> warn, String hook, Throwable failure) {
        warn.accept("[ar_velocity] hook unavailable: macro -> " + hook + " (" + failure.getClass().getSimpleName() + ")");
    }
}
