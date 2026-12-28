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

import conflux.Key;
import java.util.function.Consumer;

/**
 * Shares the latest value of each typed key with synchronous subscribers.
 *
 * <p>Instances created by {@link #create} are independent and thread-safe. The
 * first valid operation on a name, including a read or a failed revision
 * check, reserves its exact declared class until closure. Names are
 * case-sensitive and retain all whitespace. Every key starts empty at revision
 * zero. Real changes increment its revision by one. The context retains only
 * the latest snapshot. Use a bounded set of names or a bounded context
 * lifetime. Values belong to the application and must remain immutable after
 * publication, including any array or collection contents.
 *
 * <p>Writes, registrations and closure are serialized per context, including
 * delivery. Listeners run in registration order on the calling thread. A slow
 * listener delays operations on other keys in the same context. Reads can
 * observe committed state during delivery. A listener, error handler or value
 * comparison may read any open context but must return without waiting for
 * another operation. On that thread, writes, subscriptions and closure of an open
 * context are forbidden across all shared contexts. See
 * {@link Subscription#close()} for the rules on detaching listeners.
 *
 * <p>Changes are committed before delivery. A listener's runtime exception is
 * reported to the error handler and delivery continues. An {@link Error} from
 * either callback propagates to the writer, leaving the change committed.
 * Later listeners can miss that revision. The next change resumes delivery to
 * all active subscriptions without replay.
 */
public interface SharedContext extends AutoCloseable {

    /**
     * Creates an empty context owned by the caller.
     *
     * <p>Each call creates its own namespace. A context and its
     * subscriptions can be scoped with try-with-resources. In this example
     * the listener receives an empty snapshot at revision zero, followed
     * by the populated snapshot at revision one.
     *
     * <pre>{@code
     * Key<String> mode = Key.of("mode", String.class);
     * try (SharedContext context = SharedContext.create(
     *         Throwable::printStackTrace);
     *      Subscription listener = context.subscribe(
     *         mode, System.out::println)) {
     *     context.publish(mode, "active");
     * }
     * }</pre>
     *
     * <p>The error handler runs once per runtime exception from a change
     * listener. A runtime exception from the handler leaves delivery intact.
     * The context adds it to the original exception as suppressed only if it
     * is distinct, suppression is enabled and the original has no suppressed
     * exceptions.
     *
     * @param onError the non-null handler for failures after initial delivery
     * @return a fresh context to close when its scope ends
     * @throws NullPointerException if the handler is null
     */
    static SharedContext create(Consumer<? super RuntimeException> onError) {
        return new DefaultSharedContext(onError);
    }

    /**
     * Reads the latest committed snapshot without notifying listeners.
     *
     * <p>This operation may run during delivery or comparison, including
     * from a callback in a different context. Reading a previously unused
     * name reserves its declared class until closure. The returned snapshot
     * remains usable after subsequent changes and closure.
     *
     * @param <T> the value type
     * @param key the key with a non-blank name and reference type
     * @return the current snapshot, including revision zero for a new name
     * @throws NullPointerException if the key, name or type is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed or the name has a different
     *         declared class
     */
    <T> Snapshot<T> snapshot(Key<T> key);

    /**
     * Registers a listener and delivers the current snapshot once before
     * returning.
     *
     * <p>Initial delivery and registration are atomic with respect to changes.
     * Each registration receives subsequent revisions independently, even for
     * the same listener. If initial delivery fails, the registration is
     * discarded and the type stays reserved. The failure propagates directly
     * without invoking the error handler.
     *
     * <p>Initial delivery runs on the subscribing thread. Each change runs
     * on its writer's thread, in registration order. A listener can read
     * any open context and close subscriptions in its own context. It must
     * return without waiting for another operation on the context.
     *
     * @param <T> the value type
     * @param key the key with a non-blank name and reference type
     * @param listener the non-null recipient of initial and subsequent
     *         snapshots
     * @return an independent handle for this registration
     * @throws NullPointerException if the key, name, type or listener is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed, the type conflicts or called
     *         from a callback or value comparison
     * @throws RuntimeException if initial delivery throws a runtime exception
     * @throws Error if initial delivery throws an error
     */
    <T> Subscription subscribe(Key<T> key, Consumer<? super Snapshot<T>> listener);

    /**
     * Publishes a value and synchronously delivers any change.
     *
     * <p>For an occupied key, {@link java.util.Objects#deepEquals} compares
     * the new value first with the stored value second. Equality preserves the
     * stored instance and revision. A failing comparison leaves the previous
     * snapshot intact.
     *
     * <p>The context serializes changes across keys. A real change advances
     * the revision exactly once and becomes visible before the writer
     * calls listeners. A runtime exception from a listener reaches the
     * handler and delivery continues. An error stops delivery and reaches
     * the writer after the change has been committed.
     *
     * @param <T> the value type
     * @param key the key with a non-blank name and reference type
     * @param value the non-null value to share by reference
     * @return the resulting snapshot
     * @throws NullPointerException if the key, name, type or value is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed, the type conflicts or called
     *         from a callback or value comparison
     * @throws ClassCastException if the value is incompatible with the
     *         declared class
     * @throws ArithmeticException if a change would exceed
     *         {@link Long#MAX_VALUE}
     * @throws RuntimeException if value comparison throws a runtime exception
     * @throws Error if comparison, delivery or error handling throws an error
     */
    <T> Snapshot<T> publish(Key<T> key, T value);

    /**
     * Checks the revision and conditionally publishes in one atomic operation.
     *
     * <p>Validation and type reservation precede the revision check. A
     * mismatch skips value comparison and delivery. A match follows the rules
     * of {@link #publish}.
     *
     * <p>The revision check and publication share the same ordering as
     * ordinary writes. A successful change advances the revision once
     * and notifies listeners on the calling thread before returning.
     * An equal value leaves the old instance and revision in place.
     * A comparison failure leaves the snapshot intact. An error during
     * delivery propagates after the change has been committed.
     *
     * @param <T> the value type
     * @param key the key with a non-blank name and reference type
     * @param expected the non-negative revision to match
     * @param value the non-null value to share by reference
     * @return true on a revision match, including an equal value, or false on
     *         a mismatch
     * @throws NullPointerException if the key, name, type or value is null
     * @throws IllegalArgumentException if the name is blank, the type is
     *         primitive or the expected revision is negative
     * @throws IllegalStateException if closed, the type conflicts or called
     *         from a callback or value comparison
     * @throws ClassCastException if the value is incompatible, even on a
     *         revision mismatch
     * @throws ArithmeticException if a change would exceed
     *         {@link Long#MAX_VALUE}
     * @throws RuntimeException if value comparison throws a runtime exception
     * @throws Error if comparison, delivery or error handling throws an error
     */
    <T> boolean publishIfRevision(Key<T> key, long expected, T value);

    /**
     * Clears a present value and delivers the new empty snapshot. An empty key
     * keeps its revision and produces no notification. The type reservation
     * and subscriptions survive.
     *
     * <p>Removal of a present value increments the revision once. The
     * calling thread delivers the result before returning. A listener's
     * runtime exception reaches the error handler. An error during
     * delivery leaves the value removed and can interrupt the batch.
     *
     * @param <T> the value type
     * @param key the key with a non-blank name and reference type
     * @return the resulting empty snapshot
     * @throws NullPointerException if the key, name or type is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed, the type conflicts or called
     *         from a callback or value comparison
     * @throws ArithmeticException if a change would exceed
     *         {@link Long#MAX_VALUE}
     * @throws Error if delivery or error handling throws an error
     */
    <T> Snapshot<T> remove(Key<T> key);

    /**
     * Waits for ongoing delivery, including error handling, then releases all
     * subscriptions, values, type reservations and the handler. No final
     * notifications are sent. Previously issued snapshots remain valid.
     * Repeated closure has no effect.
     *
     * <p>Closure is serialized with registration and writes. Once
     * closed, every operation except repeated closure throws
     * {@link IllegalStateException}. Closing a context never closes an
     * application value.
     *
     * @throws IllegalStateException if a callback or value comparison attempts
     *         to close an open context
     */
    @Override
    void close();
}

