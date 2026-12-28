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
import static conflux.shared.TestWorkers.awaitPublishWait;
import static conflux.shared.TestWorkers.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import conflux.Key;

/**
 * Tests concurrent type reservation, subscription and conditional writes.
 * A barrier starts competing operations together. A latch holds initial
 * delivery until the test observes a waiting publisher. The tests check
 * callback thread identity, revision order and the final counter value.
 */
class SharedContextConcurrencyTest {
    private final Key<Integer> key = Key.of("counter", Integer.class);

    @Test
    void exactlyOneClassWinsConcurrentFirstAccess() throws Exception {
        Key<String> text = Key.of(key.name(), String.class);
        CyclicBarrier start = new CyclicBarrier(2);
        try (SharedContext context = SharedContext.create(Assertions::fail);
                TestWorkers workers = new TestWorkers()) {
            Future<Boolean> first = workers.submit(() -> tryReserve(context, key, start));
            Future<Boolean> second = workers.submit(() -> tryReserve(context, text, start));
            boolean numberWon = result(first);
            assertNotEquals(numberWon, result(second));
            Key<?> winner = numberWon ? key : text;
            Key<?> loser = numberWon ? text : key;
            assertEquals(0, context.snapshot(winner).revision());
            assertThrows(IllegalStateException.class, () -> context.snapshot(loser));
        }
    }

    private static boolean tryReserve(SharedContext context, Key<?> candidate, CyclicBarrier start) {
        await(start);
        try {
            context.snapshot(candidate);
            return true;
        } catch (IllegalStateException conflict) {
            return false;
        }
    }

    @Test
    void initialDeliveryPrecedesWritesToAnEmptyKey() throws Exception {
        assertEquals(List.of(0L, 1L), checkInitialDelivery(false));
    }

    @Test
    void initialDeliveryPrecedesWritesToAPopulatedKey() throws Exception {
        assertEquals(List.of(1L, 2L), checkInitialDelivery(true));
    }

    private List<Long> checkInitialDelivery(boolean populated) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> publisher = new AtomicReference<>();
        List<Snapshot<Integer>> received = new ArrayList<>();
        try (SharedContext context = SharedContext.create(Assertions::fail);
                TestWorkers workers = new TestWorkers()) {
            if (populated) {
                context.publish(key, 1);
            }
            Snapshot<Integer> initial = context.snapshot(key);
            Future<Subscription> registration = workers.submit(() -> {
                Thread subscriber = Thread.currentThread();
                return context.subscribe(key, item -> {
                    if (item.revision() == initial.revision()) {
                        assertSame(subscriber, Thread.currentThread());
                        entered.countDown();
                        await(release);
                    } else {
                        assertSame(publisher.get(), Thread.currentThread());
                    }
                    received.add(item);
                });
            });
            Future<Snapshot<Integer>> write;
            try {
                await(entered);
                write = workers.submit(() -> {
                    publisher.set(Thread.currentThread());
                    return context.publish(key, 2);
                });
                awaitPublishWait(publisher);
                assertEquals(initial, context.snapshot(key));
            } finally {
                release.countDown();
            }
            try (Subscription ignored = result(registration)) {
                Snapshot<Integer> next = new Snapshot<>(initial.revision() + 1, Optional.of(2));
                assertEquals(next, result(write));
                assertEquals(List.of(initial, next), received);
                return received.stream().map(Snapshot::revision).toList();
            }
        }
    }

    @Test
    void competingWritersAndRetryingIncrementsPreserveEveryRevision() throws Exception {
        List<Long> revisions = new ArrayList<>();
        CyclicBarrier start = new CyclicBarrier(2);
        try (SharedContext context = SharedContext.create(Assertions::fail);
                Subscription ignored = context.subscribe(key, item -> revisions.add(item.revision()));
                TestWorkers workers = new TestWorkers()) {
            Future<Boolean> first = workers.submit(() -> {
                await(start);
                return context.publishIfRevision(key, 0, 1);
            });
            Future<Boolean> second = workers.submit(() -> {
                await(start);
                return context.publishIfRevision(key, 0, 2);
            });
            boolean firstWon = result(first);
            assertNotEquals(firstWon, result(second));
            int winner = firstWon ? 1 : 2;
            assertEquals(new Snapshot<>(1, Optional.of(winner)), context.snapshot(key));

            CyclicBarrier increments = new CyclicBarrier(4);
            List<Future<Integer>> writers = new ArrayList<>();
            for (int worker = 0; worker < 4; worker++) {
                writers.add(workers.submit(() -> {
                    await(increments);
                    int successes = 0;
                    while (successes < 250 && !Thread.currentThread().isInterrupted()) {
                        Snapshot<Integer> current = context.snapshot(key);
                        if (context.publishIfRevision(key, current.revision(), current.value().orElseThrow() + 1)) {
                            successes++;
                        }
                    }
                    return successes;
                }));
            }
            for (Future<Integer> writer : writers) {
                assertEquals(250, result(writer));
            }
            assertEquals(new Snapshot<>(1001, Optional.of(winner + 1000)), context.snapshot(key));
            assertEquals(LongStream.rangeClosed(0, 1001).boxed().toList(), revisions);
        }
    }
}
