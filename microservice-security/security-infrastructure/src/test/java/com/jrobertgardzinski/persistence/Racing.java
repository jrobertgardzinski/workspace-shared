package com.jrobertgardzinski.persistence;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the same call from many threads released at one moment, the way the store's own race tests
 * do ({@code PendingStoreAtomicityTest}, {@code BruteForceRaceTest}), and counts how many said yes.
 */
final class Racing {

    private Racing() {
    }

    static int winnersOf(int racers, BooleanSupplier call) throws InterruptedException {
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(racers);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        for (int racer = 0; racer < racers; racer++) {
            new Thread(() -> {
                try {
                    go.await(10, TimeUnit.SECONDS);
                    if (call.getAsBoolean()) {
                        winners.incrementAndGet();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException failed) {
                    failures.incrementAndGet();
                } finally {
                    done.countDown();
                }
            }).start();
        }
        go.countDown();
        assertThat(done.await(60, TimeUnit.SECONDS)).as("the racers never finished").isTrue();
        assertThat(failures.get())
                .as("a racer threw: losing a race is an answer, never an error (a unique violation or"
                        + " a deadlock here is a 500 for whoever came second)")
                .isZero();
        return winners.get();
    }
}
