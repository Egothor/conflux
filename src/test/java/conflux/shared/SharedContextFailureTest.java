/**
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

import static conflux.shared.TestWorkers.await;
import static conflux.shared.TestWorkers.result;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import conflux.Key;

/**
 * Checks how failures affect registration, delivery and stored state.
 * A failed initial callback must leave the name reserved and its listener
 * detached. Subsequent failures exercise bounded suppression, including
 * concurrent reporting, and delivery after an interrupted revision.
 */
class SharedContextFailureTest {
    private final Key<String> key = Key.of("mode", String.class);
    private final Key<Integer> conflict = Key.of(key.name(), Integer.class);

    @Test
    void failedInitialDeliveryReservesTypeAndRollsBackOnlyTheListener() {
        for (boolean fatal : List.of(false, true)) {
            for (boolean read : List.of(false, true)) {
                AtomicInteger calls = new AtomicInteger();
                try (SharedContext context = SharedContext.create(Assertions::fail)) {
                    Throwable failure = fatal ? new AssertionError("initial") : new RuntimeException("initial");
                    Throwable actual = assertThrows(failure.getClass(), () -> context.subscribe(key, snapshot -> {
                        calls.incrementAndGet();
                        if (failure instanceof Error error) {
                            throw error;
                        }
                        throw (RuntimeException) failure;
                    }));
                    assertSame(failure, actual);
                    if (read) {
                        assertThrows(IllegalStateException.class, () -> context.snapshot(conflict));
                    } else {
                        assertThrows(IllegalStateException.class, () -> context.publish(conflict, 1));
                    }
                    assertEquals(new Snapshot<>(0, Optional.empty()), context.snapshot(key));
                    context.publish(key, "A");
                    assertEquals(1, calls.get());
                }
            }
        }
    }

    @Test
    void concurrentReadSeesReservedTypeDuringFailedInitialDelivery() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RuntimeException failure = new RuntimeException("initial");
        try (SharedContext context = SharedContext.create(Assertions::fail);
                TestWorkers workers = new TestWorkers()) {
            Future<RuntimeException> failed = workers.submit(() ->
                    assertThrows(RuntimeException.class, () -> context.subscribe(key, item -> {
                        entered.countDown();
                        await(release);
                        throw failure;
                    })));
            try {
                await(entered);
                assertEquals(new Snapshot<>(0, Optional.empty()), context.snapshot(key));
            } finally {
                release.countDown();
            }
            assertSame(failure, result(failed));
            assertThrows(IllegalStateException.class, () -> context.snapshot(conflict));
            assertEquals(1, context.publish(key, "A").revision());
        }
    }

    @Test
    void repeatedListenerFailureRetainsOnlyTheFirstReportingFailure() {
        RuntimeException original = new RuntimeException("listener");
        List<RuntimeException> reports = new ArrayList<>();
        checkReporting(original, error -> {
            RuntimeException report = new RuntimeException("report");
            reports.add(report);
            throw report;
        });
        assertEquals(3, reports.size());
        assertArrayEquals(new Throwable[]{reports.getFirst()}, original.getSuppressed());
    }

    @Test
    void preservesExistingSuppressedFailure() {
        RuntimeException original = new RuntimeException("listener");
        RuntimeException existing = new RuntimeException("existing");
        original.addSuppressed(existing);
        checkReporting(original, error -> { throw new RuntimeException("report"); });
        assertArrayEquals(new Throwable[]{existing}, original.getSuppressed());
    }

    @Test
    void toleratesDisabledSuppressionAndSelfSuppression() {
        RuntimeException disabled = new RuntimeException("listener", null, false, true) {};
        checkReporting(disabled, error -> { throw new RuntimeException("report"); });
        assertEquals(0, disabled.getSuppressed().length);
        RuntimeException original = new RuntimeException("listener");
        checkReporting(original, error -> { throw error; });
        assertEquals(0, original.getSuppressed().length);
    }

    private void checkReporting(RuntimeException failure, Consumer<RuntimeException> reporter) {
        List<RuntimeException> reported = new ArrayList<>();
        List<Long> delivered = new ArrayList<>();
        try (SharedContext context = SharedContext.create(error -> {
            reported.add(error);
            reporter.accept(error);
        })) {
            context.subscribe(key, item -> {
                if (item.revision() > 0) {
                    throw failure;
                }
            });
            context.subscribe(key, item -> delivered.add(item.revision()));
            for (int i = 1; i <= 3; i++) {
                Snapshot<String> expected = new Snapshot<>(i, Optional.of("value " + i));
                assertEquals(expected, context.publish(key, "value " + i));
                assertEquals(expected, context.snapshot(key));
            }
            assertEquals(List.of(failure, failure, failure), reported);
            assertEquals(List.of(0L, 1L, 2L, 3L), delivered);
        }
    }

    @Test
    void concurrentErrorHandlersAttachOnlyOneFailureToTheSharedException() throws Exception {
        RuntimeException original = new RuntimeException("listener");
        RuntimeException first = new RuntimeException("first");
        RuntimeException second = new RuntimeException("second");
        CyclicBarrier barrier = new CyclicBarrier(2);
        try (SharedContext a = SharedContext.create(error -> {
                await(barrier);
                throw first;
            });
                SharedContext b = SharedContext.create(error -> {
                    await(barrier);
                    throw second;
                });
                TestWorkers workers = new TestWorkers()) {
            for (SharedContext context : List.of(a, b)) {
                context.subscribe(key, item -> {
                    if (item.revision() > 0) {
                        throw original;
                    }
                });
            }
            Future<Snapshot<String>> writeA = workers.submit(() -> a.publish(key, "A"));
            Future<Snapshot<String>> writeB = workers.submit(() -> b.publish(key, "B"));
            assertEquals(1, result(writeA).revision());
            assertEquals(1, result(writeB).revision());
            Throwable[] suppressed = original.getSuppressed();
            assertEquals(1, suppressed.length);
            assertTrue(suppressed[0] == first || suppressed[0] == second);
        }
    }

    @Test
    void errorInterruptsOnlyTheCurrentDeliveryWithoutReplayOrDisconnection() {
        for (boolean fromReporter : List.of(false, true)) {
            List<Long> first = new ArrayList<>();
            List<Long> second = new ArrayList<>();
            AssertionError fatal = new AssertionError("fatal");
            RuntimeException failure = new RuntimeException("listener");
            try (SharedContext context = SharedContext.create(error -> {
                assertSame(failure, error);
                throw fatal;
            })) {
                context.subscribe(key, item -> {
                    first.add(item.revision());
                    if (item.revision() == 1) {
                        if (fromReporter) {
                            throw failure;
                        }
                        throw fatal;
                    }
                });
                context.subscribe(key, item -> second.add(item.revision()));
                assertSame(fatal, assertThrows(AssertionError.class, () -> context.publish(key, "A")));
                assertEquals(new Snapshot<>(1, Optional.of("A")), context.snapshot(key));
                assertEquals(new Snapshot<>(2, Optional.of("B")), context.publish(key, "B"));
                assertEquals(List.of(0L, 1L, 2L), first);
                assertEquals(List.of(0L, 2L), second);
            }
        }
    }
}
