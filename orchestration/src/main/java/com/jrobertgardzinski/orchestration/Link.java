package com.jrobertgardzinski.orchestration;

import java.util.function.Supplier;

/**
 * One link of the runner's chain (Chain of Responsibility): it does its one job around the rest of
 * the chain and hands on what the rest answered. The runner stays small because every concern it
 * has is a link with a test of its own.
 */
interface Link {

    <R> R around(Orchestration<?, ?> orchestration, Supplier<R> rest);
}
