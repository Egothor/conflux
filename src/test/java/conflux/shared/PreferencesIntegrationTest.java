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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import conflux.Key;

/**
 * Exercises the interaction between subscribers and a single state owner.
 * The tests distinguish synchronous delivery from rendering on the owner
 * thread. They check that local drafts, queued work and hidden views
 * preserve the intended revisions across updates and reconnections.
 */
class PreferencesIntegrationTest {
    /**
     * Groups two settings in one immutable value for atomic publication.
     *
     * @param name the label selected by the receiver
     * @param limit the numeric setting published with that label
     */
    private record Preferences(String name, int limit) {}

    private static final Key<Preferences> PREFERENCES = Key.of("preferences", Preferences.class);
    private static final Key<Integer> PROCESSED = Key.of("processed", Integer.class);
    private static final Preferences INITIAL = new Preferences("initial", 10);
    private static final Preferences UPDATED = new Preferences("updated", 20);

    /**
     * Tracks received preferences separately from the displayed snapshot.
     * A hidden receiver continues to accept updates without rendering them.
     * Once it has received a snapshot, it can create a local draft based on
     * that revision without publishing intermediate edits.
     */
    private static final class Receiver {
        private final List<Snapshot<Preferences>> received = new ArrayList<>();
        private Snapshot<Preferences> latest;
        private Snapshot<Preferences> displayed;
        private boolean visible = true;
        private int renders;

        void accept(Snapshot<Preferences> snapshot) {
            latest = snapshot;
            received.add(snapshot);
            if (visible) {
                render();
            }
        }

        void render() {
            displayed = latest;
            renders++;
        }

        Draft edit(Preferences proposed) {
            return new Draft(latest.revision(), proposed);
        }
    }

    /**
     * Captures a proposed edit against the revision visible when editing began.
     * Confirmation succeeds only if that revision is still current.
     *
     * @param revision the revision read before editing
     * @param proposed the complete replacement value
     */
    private record Draft(long revision, Preferences proposed) {
        boolean confirm(SharedContext context) {
            return context.publishIfRevision(PREFERENCES, revision, proposed);
        }
    }

    @Test
    void reopeningAReceiverReplaysTheCurrentValueAndLeavesOneActiveRegistration() {
        Receiver first = new Receiver();
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            Snapshot<Preferences> initial = context.publish(PREFERENCES, INITIAL);
            context.subscribe(PREFERENCES, first::accept);
            assertEquals(initial, first.latest);
            Receiver second = new Receiver();
            Subscription handle = context.subscribe(PREFERENCES, second::accept);
            assertEquals(initial, second.latest);
            for (int i = 0; i < 100; i++) {
                handle.close();
                handle = context.subscribe(PREFERENCES, second::accept);
                assertEquals(initial, second.latest);
            }
            Snapshot<Preferences> updated = context.publish(PREFERENCES, UPDATED);
            assertEquals(List.of(initial, updated), first.received);
            assertEquals(102, second.received.size());
            assertEquals(updated, second.received.getLast());
            handle.close();
        }
    }

    @Test
    void discardingADraftIsLocalAndConfirmationPublishesBothFieldsTogether() {
        Receiver first = new Receiver();
        Receiver second = new Receiver();
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            Snapshot<Preferences> initial = context.publish(PREFERENCES, INITIAL);
            context.subscribe(PREFERENCES, first::accept);
            context.subscribe(PREFERENCES, second::accept);
            Draft cancelled = first.edit(new Preferences("discarded", 30));
            assertEquals(initial.revision(), cancelled.revision());
            assertEquals(initial, context.snapshot(PREFERENCES));
            assertEquals(List.of(initial), first.received);
            assertEquals(List.of(initial), second.received);
            Draft accepted = first.edit(UPDATED);
            assertTrue(accepted.confirm(context));
            Snapshot<Preferences> expected = new Snapshot<>(2, Optional.of(UPDATED));
            assertEquals(List.of(initial, expected), first.received);
            assertEquals(first.received, second.received);
        }
    }

    @Test
    void staleDraftCannotOverwriteACommittedChangeButCanBeRetriedAfterReloading() {
        Receiver first = new Receiver();
        Receiver second = new Receiver();
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            Snapshot<Preferences> initial = context.publish(PREFERENCES, INITIAL);
            context.subscribe(PREFERENCES, first::accept);
            context.subscribe(PREFERENCES, second::accept);
            Preferences alternative = new Preferences("alternative", 30);
            Draft stale = second.edit(alternative);
            assertTrue(first.edit(UPDATED).confirm(context));
            assertFalse(stale.confirm(context));
            Snapshot<Preferences> committed = new Snapshot<>(2, Optional.of(UPDATED));
            assertEquals(committed, context.snapshot(PREFERENCES));
            assertEquals(List.of(initial, committed), first.received);
            assertEquals(first.received, second.received);
            assertTrue(second.edit(alternative).confirm(context));
            assertEquals(new Snapshot<>(3, Optional.of(alternative)), first.latest);
            assertEquals(first.received, second.received);
        }
    }

    /**
     * Transfers pending snapshots to the thread that created this owner.
     * A producer offers work to a queue of capacity one without waiting for
     * space. If the offer fails, the owner can still apply the latest pending
     * snapshot when it drains the queue.
     */
    private static final class Owner {
        private final Thread thread = Thread.currentThread();
        private final ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(1);
        private final AtomicReference<Snapshot<Preferences>> pending = new AtomicReference<>();
        private final AtomicInteger rejected = new AtomicInteger();
        private final List<Snapshot<Preferences>> rendered = new ArrayList<>();
        private int generation;

        void receive(Snapshot<Preferences> snapshot) {
            pending.set(snapshot);
            if (!queue.offer(this::applyPending)) {
                rejected.incrementAndGet();
            }
        }

        void applyPending() {
            assertSame(thread, Thread.currentThread());
            Snapshot<Preferences> snapshot = pending.getAndSet(null);
            if (snapshot != null) {
                rendered.add(snapshot);
            }
        }

        void drain() {
            assertSame(thread, Thread.currentThread());
            queue.remove().run();
            applyPending();
        }

        Generation connect(SharedContext context) {
            return new Generation(context, this, ++generation);
        }
    }

    /**
     * Represents one subscription to the preferences of a shared owner.
     * The owner assigns a new generation to each replacement. A queued task
     * checks its generation before rendering so that work from a previous
     * subscription cannot update the replacement view.
     */
    private static final class Generation implements AutoCloseable {
        private final Owner owner;
        private final int id;
        private final Subscription subscription;

        Generation(SharedContext context, Owner owner, int id) {
            this.owner = owner;
            this.id = id;
            subscription = context.subscribe(PREFERENCES, this::receive);
        }

        private void receive(Snapshot<Preferences> snapshot) {
            if (Thread.currentThread() == owner.thread) {
                owner.rendered.add(snapshot);
            } else {
                assertTrue(owner.queue.offer(() -> {
                    assertSame(owner.thread, Thread.currentThread());
                    if (owner.generation == id) {
                        owner.rendered.add(snapshot);
                    }
                }));
            }
        }

        /**
         * Ends this subscription without removing work already in the queue.
         * The owner checks the generation when it executes that work.
         */
        @Override
        public void close() {
            subscription.close();
        }
    }

    @Test
    void workerDeliversEveryRevisionWhileTheOwnerRendersOnlyTheLatest() throws Exception {
        Owner owner = new Owner();
        List<Long> revisions = new ArrayList<>();
        AtomicReference<Thread> writer = new AtomicReference<>();
        try (SharedContext context = SharedContext.create(Assertions::fail);
                TestWorkers workers = new TestWorkers()) {
            context.subscribe(PREFERENCES, snapshot -> {
                if (snapshot.revision() > 0) {
                    assertSame(writer.get(), Thread.currentThread());
                    revisions.add(snapshot.revision());
                    owner.receive(snapshot);
                }
            });
            Future<Thread> producer = workers.submit(() -> {
                writer.set(Thread.currentThread());
                for (int i = 1; i <= 100; i++) {
                    context.publish(PREFERENCES, new Preferences("worker", i));
                }
                return Thread.currentThread();
            });
            assertNotSame(owner.thread, result(producer));
            assertEquals(LongStream.rangeClosed(1, 100).boxed().toList(), revisions);
            assertEquals(1, owner.queue.size());
            assertTrue(owner.rendered.isEmpty());
            owner.drain();
            assertEquals(List.of(new Snapshot<>(100, Optional.of(new Preferences("worker", 100)))), owner.rendered);
        }
    }

    @Test
    void fullQueueLeavesAPendingSnapshotForTheOwnerWithoutAnotherWrite() throws Exception {
        Owner owner = new Owner();
        AtomicInteger unrelated = new AtomicInteger();
        try (SharedContext context = SharedContext.create(Assertions::fail);
                TestWorkers workers = new TestWorkers()) {
            context.subscribe(PREFERENCES, item -> {
                if (item.revision() > 0) {
                    owner.receive(item);
                }
            });
            assertTrue(owner.queue.offer(unrelated::incrementAndGet));
            Future<Snapshot<Preferences>> producer = workers.submit(() -> context.publish(PREFERENCES, INITIAL));
            Snapshot<Preferences> saved = result(producer);
            assertEquals(1, owner.rejected.get());
            assertEquals(saved, owner.pending.get());
            assertEquals(0, unrelated.get());
            owner.drain();
            assertEquals(1, unrelated.get());
            assertEquals(List.of(saved), owner.rendered);
            assertNull(owner.pending.get());
        }
    }

    @Test
    void staleTaskCannotUpdateAReplacementReceiverWithTheSameIdentity() throws Exception {
        Owner owner = new Owner();
        try (SharedContext context = SharedContext.create(Assertions::fail);
                TestWorkers workers = new TestWorkers()) {
            context.publish(PREFERENCES, INITIAL);
            Generation previous = owner.connect(context);
            assertEquals(List.of(context.snapshot(PREFERENCES)), owner.rendered);
            owner.rendered.clear();
            Snapshot<Preferences> saved = result(workers.submit(() -> context.publish(PREFERENCES, UPDATED)));
            assertEquals(1, owner.queue.size());
            previous.close();
            try (Generation replacement = owner.connect(context)) {
                assertNotSame(previous, replacement);
                assertEquals(List.of(saved), owner.rendered);
                owner.drain();
                assertEquals(List.of(saved), owner.rendered);
            }
        }
    }

    @Test
    void hiddenReceiverKeepsTheLatestSnapshotAndResumesWithoutResubscribing() {
        Receiver hidden = new Receiver();
        Receiver visible = new Receiver();
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            context.subscribe(PREFERENCES, hidden::accept);
            context.subscribe(PREFERENCES, visible::accept);
            hidden.visible = false;
            context.publish(PREFERENCES, INITIAL);
            Snapshot<Preferences> updated = context.publish(PREFERENCES, UPDATED);
            assertEquals(1, hidden.renders);
            assertEquals(3, visible.renders);
            assertEquals(updated, hidden.latest);
            hidden.visible = true;
            hidden.render();
            assertEquals(2, hidden.renders);
            assertEquals(updated, hidden.displayed);
            Snapshot<Preferences> empty = context.remove(PREFERENCES);
            assertEquals(Optional.empty(), hidden.displayed.value());
            assertEquals(empty, visible.displayed);
            Snapshot<Preferences> restored = context.publish(PREFERENCES, INITIAL);
            assertEquals(restored, hidden.displayed);
            assertEquals(restored, visible.displayed);
            assertEquals(hidden.received, visible.received);
        }
    }

    /**
     * Captures the two snapshots rendered by a single owner task.
     * The revision of each key remains independent.
     *
     * @param preferences the latest settings received before rendering
     * @param processed the latest count received before rendering
     */
    private record Display(Snapshot<Preferences> preferences, Snapshot<Integer> processed) {}

    /**
     * Combines updates for two keys into one task on the owner thread.
     * Each subscriber writes only its own snapshot. The owner drains the
     * queue after both publishers finish, so the task reads the latest value
     * of each key regardless of which subscriber scheduled it.
     */
    private static final class CombinedState {
        private final Thread owner = Thread.currentThread();
        private final ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(1);
        private final List<Display> rendered = new ArrayList<>();
        private Snapshot<Preferences> preferences;
        private Snapshot<Integer> processed;

        void enqueue() {
            queue.offer(() -> {
                assertSame(owner, Thread.currentThread());
                rendered.add(new Display(preferences, processed));
            });
        }
    }

    @Test
    void coalescingPreservesBothKeysInEitherFinalWriteOrder() throws Exception {
        for (boolean preferencesLast : List.of(false, true)) {
            CombinedState state = new CombinedState();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Thread> publisher = new AtomicReference<>();
            try (SharedContext context = SharedContext.create(Assertions::fail);
                    TestWorkers workers = new TestWorkers()) {
                context.subscribe(PREFERENCES, snapshot -> {
                    if (snapshot.revision() == 1) {
                        entered.countDown();
                        await(release);
                    }
                    state.preferences = snapshot;
                    state.enqueue();
                });
                context.subscribe(PROCESSED, snapshot -> {
                    state.processed = snapshot;
                    state.enqueue();
                });
                Future<Snapshot<Preferences>> first = workers.submit(() -> context.publish(PREFERENCES, INITIAL));
                Future<Snapshot<Integer>> second;
                try {
                    await(entered);
                    second = workers.submit(() -> {
                        publisher.set(Thread.currentThread());
                        return context.publish(PROCESSED, 1);
                    });
                    awaitPublishWait(publisher);
                    assertEquals(0, state.processed.revision());
                    assertEquals(1, context.snapshot(PREFERENCES).revision());
                    assertEquals(0, context.snapshot(PROCESSED).revision());
                } finally {
                    release.countDown();
                }
                assertEquals(1, result(first).revision());
                assertEquals(1, result(second).revision());
                context.publish(PROCESSED, 2);
                if (preferencesLast) {
                    context.publish(PROCESSED, 3);
                    context.publish(PREFERENCES, UPDATED);
                } else {
                    context.publish(PREFERENCES, UPDATED);
                    context.publish(PROCESSED, 3);
                }
                assertEquals(1, state.queue.size());
                state.queue.remove().run();
                assertEquals(List.of(new Display(new Snapshot<>(2, Optional.of(UPDATED)),
                        new Snapshot<>(3, Optional.of(3)))), state.rendered);
            }
        }
    }
}
