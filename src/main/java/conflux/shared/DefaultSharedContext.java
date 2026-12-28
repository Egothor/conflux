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
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

/**
 * Serializes changes and delivery per instance. The order lock may enclose the
 * state lock, never the reverse.
 *
 * <p>Each instance owns one state store, including the namespace and
 * registrations. The caller owns the context lifetime. A subscription
 * controls exactly one listener and does not own the context.
 *
 * <p>Only mutations and synchronous delivery require the order lock.
 * Readers can inspect the committed state while application code runs.
 * Closure follows the same lock order and releases all registrations
 * without invalidating snapshots already held by callers.
 */
final class DefaultSharedContext implements SharedContext {
    /**
     * Owns the namespace and synchronization primitives for this context.
     * The same store remains available for closure checks after cleanup.
     */
    /* package */ final ContextState state;

    /**
     * Creates an empty context with an independent namespace and locks.
     *
     * <p>The context retains the handler until closure. Its owner must
     * arrange closure after the last operation that needs the context.
     *
     * @param onError the handler for listener failures after registration
     * @throws NullPointerException if the handler is null
     */
    /* package */ DefaultSharedContext(Consumer<? super RuntimeException> onError) {
        state = new ContextState(onError);
    }

    /**
     * Reads the committed snapshot for a name under the state lock.
     *
     * <p>Reads can proceed during delivery and value comparison. A read of
     * a previously unused name reserves its class and returns an empty
     * snapshot at revision zero. For a reserved name, the read returns
     * the stored snapshot after checking the declared class.
     *
     * @param <T> the declared value type
     * @param key the key with a non-blank name and reference type
     * @return the snapshot current at the instant of the read
     * @throws NullPointerException if the key, name or type is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed or the name has a different
     *         reserved class
     */
    @Override
    public <T> Snapshot<T> snapshot(Key<T> key) {
        return state.snapshot(key);
    }

    /**
     * Registers a listener and synchronously supplies its initial snapshot.
     *
     * <p>The order lock prevents a change from intervening between the
     * initial snapshot and registration. The listener may read any open
     * context and detach other subscriptions in this context. If delivery
     * fails, only the new registration is removed. The class remains reserved.
     *
     * @param <T> the declared value type
     * @param key the key with a non-blank name and reference type
     * @param listener the non-null recipient of this key's snapshots
     * @return the handle for this registration
     * @throws NullPointerException if the key, name, type or listener is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed, the class conflicts or the
     *         caller is in a callback or value comparison
     * @throws RuntimeException if initial delivery fails with an exception
     * @throws Error if initial delivery fails with an error
     */
    @Override
    public <T> Subscription subscribe(Key<T> key, Consumer<? super Snapshot<T>> listener) {
        Delivery.checkMutation();
        state.order.lock();
        try {
            state.checkOpen();
            ContextState.validate(key);
            Objects.requireNonNull(listener, "listener");
            KeySlot slot = state.reserve(key, Optional.empty());
            Registration<T> registration = new Registration<>(this, slot, listener);
            slot.subscribers.add(registration);
            state.delivery.initialize(registration);
            return registration;
        } finally {
            state.order.unlock();
        }
    }

    /**
     * Publishes a value under the context's order lock.
     *
     * <p>A change becomes visible to readers before synchronous delivery.
     * An equal value leaves the old instance and revision in place. A
     * comparison failure leaves the snapshot intact. An error during
     * delivery propagates after the change has been committed.
     *
     * @param <T> the declared value type
     * @param key the key with a non-blank name and reference type
     * @param value the non-null value to retain by reference
     * @return the resulting snapshot
     * @throws NullPointerException if the key, name, type or value is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed, the class conflicts or the
     *         caller is in a callback or value comparison
     * @throws ClassCastException if the value has an incompatible type
     * @throws ArithmeticException if the revision would overflow
     * @throws RuntimeException if comparison throws a runtime exception
     * @throws Error if comparison, delivery or error handling fails with an
     *         error
     */
    @Override
    public <T> Snapshot<T> publish(Key<T> key, T value) {
        return state.write(key, OptionalLong.empty(), value, false).orElseThrow();
    }

    /**
     * Checks the revision and applies a matching write under one order lock.
     *
     * <p>A valid attempt reserves the name even on a mismatch. A mismatch
     * skips comparison and delivery. A matching write publishes only a
     * real change, using the same comparison and delivery rules as
     * {@link #publish}.
     *
     * @param <T> the declared value type
     * @param key the key with a non-blank name and reference type
     * @param expected the non-negative revision to match
     * @param value the non-null candidate, checked before the revision
     * @return true on a match, including an equal value, or false otherwise
     * @throws NullPointerException if the key, name, type or value is null
     * @throws IllegalArgumentException if the name is blank, the type is
     *         primitive or the expected revision is negative
     * @throws IllegalStateException if closed, the class conflicts or the
     *         caller is in a callback or value comparison
     * @throws ClassCastException if the value has an incompatible type
     * @throws ArithmeticException if the revision would overflow
     * @throws RuntimeException if comparison throws a runtime exception
     * @throws Error if comparison, delivery or error handling fails with an
     *         error
     */
    @Override
    public <T> boolean publishIfRevision(Key<T> key, long expected, T value) {
        return state.write(key, OptionalLong.of(expected), value, false).isPresent();
    }

    /**
     * Clears a present value while retaining the type and subscriptions.
     *
     * <p>The order lock serializes removal with writes and registration.
     * A present value produces an empty snapshot at the next revision and
     * synchronous delivery. An empty key keeps its snapshot without delivery.
     *
     * @param <T> the declared value type
     * @param key the key with a non-blank name and reference type
     * @return the resulting empty snapshot
     * @throws NullPointerException if the key, name or type is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed, the class conflicts or the
     *         caller is in a callback or value comparison
     * @throws ArithmeticException if the revision would overflow
     * @throws Error if delivery or error handling fails after removal
     */
    @Override
    public <T> Snapshot<T> remove(Key<T> key) {
        return state.write(key, OptionalLong.empty(), null, true).orElseThrow();
    }

    /**
     * Waits for the order lock and releases the context's owned state.
     *
     * <p>The lock covers the full delivery batch, including error handling.
     * Closure detaches every subscription without sending a final snapshot.
     * A closed context accepts repeated closure from any thread, including
     * calls made during callbacks or value comparison.
     *
     * @throws IllegalStateException if a callback or comparison attempts to
     *         close an open context
     */
    @Override
    public void close() {
        if (state.isOpen()) {
            Delivery.checkMutation();
            state.order.lock();
            try {
                state.clear();
            } finally {
                state.order.unlock();
            }
        }
    }
}

