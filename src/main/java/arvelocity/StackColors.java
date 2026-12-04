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

import net.minecraft.world.item.ItemStack;

/**
 * Implemented by the colours Accelerated Rendering draws the item model of a stack with (through the accessor mixin
 * of the branch item-stacks). Code outside that branch asks for this interface rather than for the mixin: a mixin
 * that is not applied may not be referred to at all.
 */
public interface StackColors {
    ItemStack arvelocity$itemStack();
}
