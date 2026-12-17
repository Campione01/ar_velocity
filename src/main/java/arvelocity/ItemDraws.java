// SPDX-License-Identifier: GPL-3.0-or-later
package arvelocity;

import java.util.Arrays;
import java.util.IdentityHashMap;

/** Use only identities available at the actual ItemRenderer call. An ordinal alone
 * cannot distinguish two hands, two display slots or a replaced stack. */
final class ItemDraws {
    static final class Key {
        final Object owner, context, model;
        final boolean left, requireOrigin;
        Key next;

        Key(Object owner, Object context, boolean left, Object model) {
            this.owner = owner;
            this.context = context;
            this.left = left;
            this.model = model;
            String role = context instanceof Enum<?> e ? e.name() : "";
            // An arbitrary FIXED transform can represent any of several slots.
            requireOrigin = !("THIRD_PERSON_LEFT_HAND".equals(role) || "THIRD_PERSON_RIGHT_HAND".equals(role)
                    || "GROUND".equals(role) && owner instanceof net.minecraft.world.entity.item.ItemEntity);
        }
    }

    private IdentityHashMap<Object, Key> previous = new IdentityHashMap<>(), now = new IdentityHashMap<>();
    private Key[] path = new Key[4];
    private int depth;

    void reset() {
        while (depth > 0) path[--depth] = null;
    }

    void advance() {
        reset();
        var recycled = previous;
        recycled.clear();
        previous = now;
        now = recycled;
    }

    Key current(Object owner) {
        Key key = depth == 0 ? null : path[depth - 1];
        return key != null && key.owner == owner ? key : null;
    }

    private static boolean same(Key k, Object owner, Object context, boolean left, Object model) {
        return k.owner == owner && k.context == context && k.left == left && k.model == model;
    }

    int enter(Object owner, Object stack, Object context, boolean left, Object model) {
        Key head = now.get(stack), k = head;
        while (k != null && !same(k, owner, context, left, model)) k = k.next;
        if (k == null) {
            // Splice the matching token out of last frame's list. Keep only two frames.
            Key prior = null;
            k = previous.get(stack);
            while (k != null && !same(k, owner, context, left, model)) {
                prior = k;
                k = k.next;
            }
            if (k == null) k = new Key(owner, context, left, model);
            else if (prior != null) prior.next = k.next;
            else previous.put(stack, k.next);
            k.next = head;
            now.put(stack, k);
        }
        if (depth == path.length) path = Arrays.copyOf(path, depth * 2);
        path[depth] = k;
        return depth++;
    }

    void leave(int before) {
        while (depth > before) path[--depth] = null;
    }
}
