package com.koshnarek.musecompanion;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class StackTransferPlanTest {
    @Test void mergesBeforeUsingEmptySlots() {
        var slots = new StackTransferPlan.Slot[] {
                new StackTransferPlan.Slot(0, 64, false, true),
                new StackTransferPlan.Slot(60, 64, true, true),
                new StackTransferPlan.Slot(2, 64, false, true),
                new StackTransferPlan.Slot(0, 64, false, false)
        };
        assertArrayEquals(new int[] {6, 4, 0, 0}, StackTransferPlan.plan(10, slots));
    }

    @Test void partialTransferNeverExceedsCapacity() {
        var slots = new StackTransferPlan.Slot[] {
                new StackTransferPlan.Slot(15, 16, true, true),
                new StackTransferPlan.Slot(0, 16, false, true)
        };
        assertArrayEquals(new int[] {1, 16}, StackTransferPlan.plan(40, slots));
        assertArrayEquals(new int[] {0, 0}, StackTransferPlan.plan(0, slots));
    }
}
