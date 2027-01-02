package com.koshnarek.musecompanion;

/** Plans a bounded transfer, filling compatible stacks before empty slots. */
final class StackTransferPlan {
    record Slot(int count, int limit, boolean compatible, boolean allowed) {}
    private StackTransferPlan() {}

    static int[] plan(int requested, Slot[] slots) {
        int[] amounts = new int[slots.length];
        int remaining = Math.max(0, requested);
        for (int pass = 0; pass < 2 && remaining > 0; pass++) {
            for (int i = 0; i < slots.length && remaining > 0; i++) {
                Slot slot = slots[i];
                if (!slot.allowed() || (pass == 0 ? slot.count() == 0 || !slot.compatible() : slot.count() != 0)) continue;
                int amount = Math.min(remaining, Math.max(0, slot.limit() - slot.count()));
                amounts[i] = amount;
                remaining -= amount;
            }
        }
        return amounts;
    }
}
