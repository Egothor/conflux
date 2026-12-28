/*
 * Copyright (C) 2025, Leo Galambos
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * 3. All advertising materials mentioning features or use of this software must
 *    display the following acknowledgement:
 *    This product includes software developed by the Egothor project.
 *
 * 4. Neither the name of the copyright holder nor the names of its contributors
 *    may be used to endorse or promote products derived from this software
 *    without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package conflux.shared;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import conflux.Key;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assertions;

/**
 * Runs one delivery scenario per child JVM.
 * Each scenario must finish its worker tasks within the prescribed limits.
 * An uncaught assertion or exception produces a nonzero exit status that
 * the parent test reports with the child process output.
 */
final class DeliveryScenarios {
    private static final Key<Integer> A = Key.of("a", Integer.class);
    private static final Key<Integer> B = Key.of("b", Integer.class);
    private final ExecutorService workers = Executors.newFixedThreadPool(3);

    /**
     * Runs exactly one scenario and bounds worker cleanup.
     *
     * @param args the scenario identifier
     * @throws Exception if a worker fails or does not terminate
     */
    public static void main(String[] args) throws Exception {
        DeliveryScenarios scenarios = new DeliveryScenarios();
        try {
            switch (args[0]) {
                case "D01" -> directRecursion();
                case "D02" -> scenarios.crossContext();
                case "D03" -> {
                    for (boolean context : List.of(false, true)) {
                        scenarios.closeDuringDelivery(context, false);
                        scenarios.closeDuringDelivery(context, true);
                    }
                }
                case "D04" -> selfClosure();
                case "D05" -> errorHandler();
                case "D06" -> comparison();
                case "D07" -> {
                    for (boolean externalFirst : List.of(false, true)) {
                        for (boolean failure : List.of(false, true)) {
                            scenarios.concurrentClosure(externalFirst, failure);
                        }
                    }
                }
                case "D08" -> scenarios.independentKeys();
                default -> throw new IllegalArgumentException(args[0]);
            }
        } finally {
            scenarios.workers.shutdownNow();
            assertTrue(scenarios.workers.awaitTermination(2, SECONDS), "Worker shutdown timed out");
        }
    }

    private static SharedContext context() {
        return SharedContext.create(Assertions::fail);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(2, SECONDS), "Latch timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(2, SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (java.util.concurrent.BrokenBarrierException | java.util.concurrent.TimeoutException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void rejected(Runnable action) {
        assertThrows(IllegalStateException.class, action::run);
    }

    private static void rejectChanges(SharedContext context, Key<Integer> key) {
        rejected(() -> context.publish(key, 9));
        rejected(() -> context.publishIfRevision(key, context.snapshot(key).revision(), 9));
        rejected(() -> context.remove(key));
        rejected(() -> context.subscribe(key, snapshot -> fail("Nested delivery")));
        rejected(context::close);
    }

    private static void directRecursion() {
        try (SharedContext context = context()) {
            List<Long> revisions = new ArrayList<>();
            context.subscribe(A, snapshot -> {
                revisions.add(snapshot.revision());
                rejectChanges(context, A);
                rejectChanges(context, B);
                rejected(() -> context.publish(null, null));
            });
            assertEquals(1, context.publish(A, 1).revision());
            assertEquals(2, context.publish(A, 2).revision());
            assertEquals(List.of(0L, 1L, 2L), revisions);
            assertEquals(0, context.snapshot(B).revision());
            assertEquals(1, context.publish(B, 1).revision());
        }
    }

    private void crossContext() throws Exception {
        try (SharedContext left = context(); SharedContext right = context()) {
            CyclicBarrier barrier = new CyclicBarrier(2);
            var first = new AtomicReference<Subscription>();
            var second = new AtomicReference<Subscription>();
            List<Long> leftRevisions = new ArrayList<>();
            List<Long> rightRevisions = new ArrayList<>();
            first.set(left.subscribe(A, peer(right, second, barrier, leftRevisions)));
            second.set(right.subscribe(A, peer(left, first, barrier, rightRevisions)));
            for (int value = 1; value <= 2; value++) {
                int next = value;
                Future<?> a = workers.submit(() -> left.publish(A, next));
                Future<?> b = workers.submit(() -> right.publish(A, next));
                a.get(2, SECONDS);
                b.get(2, SECONDS);
            }
            assertEquals(List.of(0L, 1L, 2L), leftRevisions);
            assertEquals(leftRevisions, rightRevisions);
        }
    }

    private static Consumer<Snapshot<Integer>> peer(SharedContext other, AtomicReference<Subscription> handle,
            CyclicBarrier barrier, List<Long> revisions) {
        return snapshot -> {
            revisions.add(snapshot.revision());
            if (snapshot.revision() > 0) {
                await(barrier);
                assertEquals(snapshot, other.snapshot(A));
                rejectChanges(other, A);
                rejected(handle.get()::close);
                await(barrier);
            }
        };
    }

    private static void selfClosure() {
        try (SharedContext context = context()) {
            var handle = new AtomicReference<Subscription>();
            List<Long> first = new ArrayList<>();
            List<Long> second = new ArrayList<>();
            handle.set(context.subscribe(A, snapshot -> {
                first.add(snapshot.revision());
                if (snapshot.revision() == 1) {
                    handle.get().close();
                    rejected(context::close);
                }
            }));
            context.subscribe(A, snapshot -> second.add(snapshot.revision()));
            context.publish(A, 1);
            context.publish(A, 2);
            assertEquals(List.of(0L, 1L), first);
            assertEquals(List.of(0L, 1L, 2L), second);
        }
    }

    private static void errorHandler() {
        AtomicInteger failures = new AtomicInteger();
        RuntimeException failure = new IllegalArgumentException("notification");
        var current = new AtomicReference<SharedContext>();
        try (SharedContext other = context(); SharedContext context = SharedContext.create(error -> {
            assertSame(failure, error);
            failures.incrementAndGet();
            rejectChanges(current.get(), A);
            rejectChanges(other, A);
        })) {
            current.set(context);
            context.subscribe(A, snapshot -> {
                if (snapshot.revision() == 1) {
                    throw failure;
                }
            });
            List<Long> revisions = new ArrayList<>();
            context.subscribe(A, snapshot -> revisions.add(snapshot.revision()));
            context.publish(A, 1);
            context.publish(A, 2);
            assertEquals(1, failures.get());
            assertEquals(List.of(0L, 1L, 2L), revisions);
            assertEquals(0, other.snapshot(A).revision());
        }

        failures.set(0);
        try (SharedContext context = SharedContext.create(error -> failures.incrementAndGet())) {
            RuntimeException caught = assertThrows(RuntimeException.class, () -> context.subscribe(A, snapshot -> {
                throw failure;
            }));
            assertSame(failure, caught);
            assertEquals(1, context.publish(A, 1).revision());
            assertEquals(0, failures.get());
        }
    }

    /**
     * Records the arguments passed to this instance during equality checks.
     * Each comparison runs the supplied action and uses reference identity.
     * The test can therefore distinguish the proposed value from the stored
     * value and exercise reentrant calls during comparison.
     */
    private static final class Probe {
        private final Runnable comparison;
        private final List<Object> arguments = new ArrayList<>();

        Probe(Runnable comparison) {
            this.comparison = comparison;
        }

        @Override
        public boolean equals(Object other) {
            arguments.add(other);
            comparison.run();
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    private static void comparison() {
        Key<Probe> key = Key.of("probe", Probe.class);
        for (boolean conditional : List.of(true, false)) {
            try (SharedContext context = context()) {
                Probe stored = new Probe(() -> fail("Stored value compared"));
                Probe candidate = new Probe(() -> {});
                context.publish(key, stored);
                assertFalse(context.publishIfRevision(key, 0, candidate));
                assertTrue(stored.arguments.isEmpty());
                assertTrue(candidate.arguments.isEmpty());
                if (conditional) {
                    assertTrue(context.publishIfRevision(key, 1, candidate));
                } else {
                    assertEquals(2, context.publish(key, candidate).revision());
                }
                assertEquals(1, candidate.arguments.size());
                assertSame(stored, candidate.arguments.getFirst());
                assertTrue(stored.arguments.isEmpty());
            }
        }
        try (SharedContext context = context(); SharedContext other = context()) {
            Probe stored = new Probe(() -> fail("Stored value compared"));
            Snapshot<Probe> before = context.publish(key, stored);
            List<Long> revisions = new ArrayList<>();
            Subscription handle = context.subscribe(key, item -> revisions.add(item.revision()));
            Probe recursive = new Probe(() -> {
                rejected(handle::close);
                rejectChanges(other, A);
                assertSame(before, context.snapshot(key));
                context.publish(A, 1);
            });
            rejected(() -> context.publish(key, recursive));
            assertSame(before, context.snapshot(key));
            assertEquals(List.of(1L), revisions);
            assertEquals(0, context.snapshot(A).revision());
            assertEquals(2, context.publish(key, new Probe(() -> {})).revision());
            assertEquals(List.of(1L, 2L), revisions);
        }
    }

    /**
     * Tracks an operation submitted to a scenario worker.
     * The worker records its identity before calling the operation. Tests
     * inspect its stack to distinguish a wait inside the target method from
     * a task that has yet to start. Some scenarios also permit completion.
     */
    private final class Pending {
        private final AtomicReference<Thread> thread = new AtomicReference<>();
        private final Future<?> result;

        Pending(Runnable operation) {
            result = workers.submit(() -> {
                thread.set(Thread.currentThread());
                operation.run();
            });
        }

        void awaitWait(String method, boolean allowCompletion) throws Exception {
            long start = System.nanoTime();
            while (System.nanoTime() - start < SECONDS.toNanos(2)) {
                if (result.isDone()) {
                    result.get(2, SECONDS);
                    assertTrue(allowCompletion, method + " returned before release");
                    return;
                }
                Thread worker = thread.get();
                if (worker != null && waitingIn(worker, method)) {
                    return;
                }
                Thread.yield();
            }
            fail("No wait observed in " + method);
        }

        void finish() throws Exception {
            result.get(2, SECONDS);
        }
    }

    private static boolean waitingIn(Thread worker, String method) {
        Thread.State state = worker.getState();
        if (state != Thread.State.BLOCKED && state != Thread.State.WAITING) {
            return false;
        }
        for (StackTraceElement frame : worker.getStackTrace()) {
            if (frame.getClassName().startsWith("conflux.shared.") && frame.getMethodName().equals(method)) {
                return true;
            }
        }
        return false;
    }

    private void closeDuringDelivery(boolean closeContext, boolean errorHandler) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger finished = new AtomicInteger();
        Runnable hold = () -> {
            entered.countDown();
            await(release);
            finished.incrementAndGet();
        };
        try (SharedContext context = SharedContext.create(error -> {
            errors.incrementAndGet();
            hold.run();
        })) {
            Subscription handle = context.subscribe(A, snapshot -> {
                if (snapshot.revision() == 1) {
                    if (errorHandler) {
                        throw new IllegalArgumentException("notification");
                    }
                    hold.run();
                }
            });
            Future<?> writer = workers.submit(() -> context.publish(A, 1));
            Pending closing;
            try {
                await(entered);
                Future<Snapshot<Integer>> reader = workers.submit(() -> context.snapshot(A));
                assertEquals(1, reader.get(2, SECONDS).value().orElseThrow());
                closing = new Pending(() -> {
                    if (closeContext) {
                        context.close();
                    } else {
                        handle.close();
                    }
                    if (closeContext || !errorHandler) {
                        assertEquals(1, finished.get(), "Premature close");
                    }
                });
                closing.awaitWait("close", errorHandler && !closeContext);
            } finally {
                release.countDown();
            }
            writer.get(2, SECONDS);
            closing.finish();
            assertEquals(errorHandler ? 1 : 0, errors.get());
            assertEquals(1, finished.get());
            if (closeContext) {
                rejected(() -> context.snapshot(A));
            } else {
                context.publish(A, 2);
                assertEquals(1, finished.get());
                assertEquals(errorHandler ? 1 : 0, errors.get());
            }
        }
    }

    private void concurrentClosure(boolean externalFirst, boolean failure) throws Exception {
        CountDownLatch beforeClose = new CountDownLatch(1);
        CountDownLatch allowClose = new CountDownLatch(1);
        CountDownLatch detached = new CountDownLatch(1);
        CountDownLatch allowReturn = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        AtomicReference<Subscription> first = new AtomicReference<>();
        AtomicInteger failures = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        List<Long> a = new ArrayList<>();
        List<Long> b = new ArrayList<>();
        try (SharedContext context = SharedContext.create(error -> failures.incrementAndGet());
                SharedContext foreign = context()) {
            first.set(context.subscribe(A, snapshot -> {
                a.add(snapshot.revision());
                if (snapshot.revision() == 1) {
                    if (externalFirst) {
                        beforeClose.countDown();
                        await(allowClose);
                    }
                    first.get().close();
                    detached.countDown();
                    await(allowReturn);
                    completed.incrementAndGet();
                    if (failure) {
                        throw new IllegalArgumentException("after detach");
                    }
                }
            }));
            context.subscribe(A, snapshot -> {
                b.add(snapshot.revision());
                if (snapshot.revision() == 1) {
                    assertEquals(failure ? 1 : 0, failures.get());
                    secondEntered.countDown();
                    await(releaseSecond);
                }
            });
            Future<?> writer = workers.submit(() -> context.publish(A, 1));
            Pending closing;
            try {
                await(externalFirst ? beforeClose : detached);
                closing = new Pending(() -> {
                    first.get().close();
                    assertEquals(1, completed.get(), "External close returned before A finished");
                });
                closing.awaitWait("close", false);
                allowClose.countDown();
                await(detached);
                closing.awaitWait("close", false);
                assertEquals(0, completed.get());
                foreign.subscribe(B, snapshot -> {
                    if (snapshot.revision() == 0) {
                        rejected(first.get()::close);
                    } else {
                        first.get().close();
                    }
                });
                allowReturn.countDown();
                await(secondEntered);
            } finally {
                allowClose.countDown();
                allowReturn.countDown();
                releaseSecond.countDown();
            }
            writer.get(2, SECONDS);
            closing.finish();
            assertEquals(1, foreign.publish(B, 1).revision());
            context.publish(A, 2);
            assertEquals(List.of(0L, 1L), a);
            assertEquals(List.of(0L, 1L, 2L), b);
            assertEquals(failure ? 1 : 0, failures.get());
        }
    }

    private void independentKeys() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger finished = new AtomicInteger();
        List<Long> revisions = new ArrayList<>();
        try (SharedContext context = context(); SharedContext other = context()) {
            context.publish(A, 1);
            context.publish(B, 1);
            context.subscribe(A, snapshot -> {
                if (snapshot.revision() == 2) {
                    entered.countDown();
                    await(release);
                    finished.incrementAndGet();
                }
            });
            context.subscribe(B, snapshot -> {
                if (snapshot.revision() == 2) {
                    assertEquals(1, finished.get());
                }
                revisions.add(snapshot.revision());
            });
            Future<?> writer = workers.submit(() -> context.publish(A, 2));
            Pending second;
            try {
                await(entered);
                second = new Pending(() -> context.publish(B, 2));
                second.awaitWait("publish", false);
                Future<?> reader = workers.submit(() -> {
                    assertEquals(2, context.snapshot(A).revision());
                    assertEquals(1, context.snapshot(B).revision());
                    assertEquals(1, other.publish(A, 1).revision());
                });
                reader.get(2, SECONDS);
            } finally {
                release.countDown();
            }
            writer.get(2, SECONDS);
            second.finish();
            assertEquals(2, context.snapshot(B).revision());
            assertEquals(List.of(1L, 2L), revisions);
        }
    }
}
