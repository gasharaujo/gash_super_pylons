package net.gasharaujo.superpylons.block;

import java.util.function.BooleanSupplier;

final class PylonEnergy {
    record State(long amount, long tick, long received, long sent) {}

    private long amount;
    private long tick = Long.MIN_VALUE;
    private long received;
    private long sent;
    private final BooleanSupplier creative;

    PylonEnergy() { this(() -> false); }
    PylonEnergy(BooleanSupplier creative) { this.creative = creative; }
    long available(long capacity) { return amount > 0 && creative.getAsBoolean() ? Math.max(amount, capacity) : amount; }

    long amount() { return amount; }

    long limit(boolean input, long requested, long capacity, long rate, long now) {
        long used = rate != Long.MAX_VALUE && now == tick ? (input ? received : sent) : 0;
        long available = input ? capacity - amount : available(capacity);
        return Math.max(0, Math.min(requested, Math.min(available, rate - used)));
    }

    void transfer(boolean input, long moved, long now) {
        if (now != tick) {
            tick = now;
            received = 0;
            sent = 0;
        }
        if (input) {
            received += Math.min(moved, Long.MAX_VALUE - received);
            amount += moved;
        } else {
            sent += Math.min(moved, Long.MAX_VALUE - sent);
            if (!creative.getAsBoolean()) amount -= moved;
        }
    }

    State snapshot() { return new State(amount, tick, received, sent); }

    void restore(State state) {
        amount = state.amount();
        tick = state.tick();
        received = state.received();
        sent = state.sent();
    }
}
