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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Owns one context's namespace, delivery policy and error handler.
 *
 * <p>The state lock protects reservations, snapshots and closure. The order
 * lock serializes changes, registration and delivery. A writer may acquire
 * the state lock while holding the order lock. Readers acquire only the
 * state lock, which never spans an application callback or comparison.
 *
 * <p>The error handler is non-null precisely while the context is open.
 * Closure releases it under both locks and clears the namespace.
 */
final class ContextState {
    /**
     * Serializes writes, registration and delivery across all keys.
     * Reentrancy permits a listener to detach its own subscription.
     */
    /* package */ final ReentrantLock order = new ReentrantLock();
    /**
     * Coordinates callbacks and value comparisons under the order lock.
     * The delivery policy retains no listener between invocations.
     */
    /* package */ final Delivery delivery = new Delivery(order);
    /**
     * Coordinates access to the namespace and committed snapshots.
     * A thread holding this lock must never acquire the order lock.
     */
    private final ReentrantLock lock = new ReentrantLock();
    /**
     * Maps exact names to their type reservations and current snapshots.
     * The state lock protects compound operations on the map and its slots.
     */
    /* package */ final Map<String, KeySlot> slots = new ConcurrentHashMap<>();
    /**
     * Receives runtime failures from change listeners while the context
     * is open. Closure clears it under both locks to mark the closed state.
     */
    /* package */ Consumer<? super RuntimeException> onError;

    /**
     * Creates a state store with a handler for change failures.
     *
     * <p>The handler belongs to this context for its lifetime. Only failed
     * change notifications reach it. Initial delivery propagates failures
     * to the registering caller.
     *
     * @param onError the non-null error handler
     * @throws NullPointerException if the handler is null
     */
    /* package */ ContextState(Consumer<? super RuntimeException> onError) {
        this.onError = Objects.requireNonNull(onError, "onError");
    }

    /**
     * Returns whether the context is open.
     *
     * <p>The result is current while the state lock is held. A caller
     * intending to mutate the namespace must recheck after acquiring the
     * order lock because closure may intervene.
     *
     * @return true until closure releases the error handler
     */
    /* package */ boolean isOpen() {
        lock.lock();
        try {
            return onError != null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Rejects access after the context has released its resources.
     *
     * <p>The caller must hold either the state lock or the order lock.
     * Closure takes both locks before clearing the handler, so its
     * presence is a stable indication of openness under either lock.
     *
     * @throws IllegalStateException if the context has closed
     */
    /* package */ void checkOpen() {
        if (onError == null) {
            throw new IllegalStateException("Context is closed");
        }
    }

    /**
     * Checks a key before consulting its reservation.
     *
     * <p>This check preserves the exact spelling of the name and permits
     * reference types, including arrays. It creates no reservation.
     *
     * @param key the key supplied by the caller
     * @throws NullPointerException if the key, name or type is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     */
    /* package */ static void validate(Key<?> key) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(key.name(), "key.name");
        Objects.requireNonNull(key.type(), "key.type");
        if (key.name().isBlank() || key.type().isPrimitive()) {
            throw new IllegalArgumentException("Expected a non-blank key name and a reference type");
        }
    }

    /**
     * Checks type identity and the proposed value before reserving a new name.
     * The caller holds the order lock.
     *
     * <p>The caller has checked that the context is open. The short state
     * lock makes validation and reservation indivisible with respect to
     * concurrent reads.
     *
     * @param key the validated key
     * @param value the proposed value, empty for operations without a value
     * @return the matching slot
     * @throws IllegalStateException if the reserved class differs
     * @throws ClassCastException if the candidate is incompatible
     */
    /* package */ KeySlot reserve(Key<?> key, Optional<?> value) {
        lock.lock();
        try {
            return lookup(key, value);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Resolves a validated key while holding the state lock.
     *
     * <p>The caller has verified openness. Class identity takes precedence
     * over casting the proposed value. Both checks precede insertion so
     * a rejected value cannot reserve a name.
     *
     * @param key the key
     * @param value the optional candidate value
     * @return the reserved slot
     * @throws IllegalStateException if the reserved class differs
     * @throws ClassCastException if the candidate is incompatible
     */
    private KeySlot lookup(Key<?> key, Optional<?> value) {
        KeySlot slot = slots.get(key.name());
        if (slot != null && slot.type != key.type()) {
            throw new IllegalStateException("Different class already reserved for " + key.name());
        }
        value.ifPresent(key.type()::cast);
        if (slot == null) {
            slot = new KeySlot(key.type());
            slots.put(key.name(), slot);
        }
        return slot;
    }

    /**
     * Reads a snapshot and reserves the name in the same critical section.
     *
     * <p>The reader takes only the state lock. It may observe a newly
     * committed revision while its listeners are still running, or the
     * previous revision while a candidate is being compared.
     *
     * @param <T> the requested value type
     * @param key the key to read
     * @return the latest committed snapshot
     * @throws NullPointerException if the key, name or type is null
     * @throws IllegalArgumentException if the name is blank or the type is
     *         primitive
     * @throws IllegalStateException if closed or the reserved class differs
     */
    /* package */ <T> Snapshot<T> snapshot(Key<T> key) {
        lock.lock();
        try {
            checkOpen();
            validate(key);
            return lookup(key, Optional.empty()).snapshot();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Applies the common validation, revision check and publication protocol.
     *
     * <p>The order lock spans the revision check, comparison, commit and
     * delivery. Validation precedes reservation, which precedes the
     * optional revision check. A mismatch leaves the reservation intact
     * and skips comparison and delivery. A callback or comparison must
     * fail before waiting for the order lock.
     *
     * @param <T> the key's value type
     * @param key the target key
     * @param expected the optional revision precondition
     * @param value the proposed value, null only for removal
     * @param removing whether to clear the value
     * @return the resulting snapshot, or empty on a revision mismatch
     * @throws NullPointerException if the key, name, type or required value
     *         is null
     * @throws IllegalArgumentException if the name is blank, the type is
     *         primitive or the expected revision is negative
     * @throws IllegalStateException if closed, the class conflicts or the
     *         caller is in a callback or comparison
     * @throws ClassCastException if the proposed value is incompatible
     * @throws ArithmeticException if the revision would overflow
     * @throws RuntimeException if comparison throws a runtime exception
     * @throws Error if comparison, delivery or error handling throws an error
     */
    /* package */ <T> Optional<Snapshot<T>> write(Key<T> key, OptionalLong expected, T value, boolean removing) {
        Delivery.checkMutation();
        order.lock();
        try {
            checkOpen();
            validate(key);
            Optional<T> proposed = removing ? Optional.empty() : Optional.of(value);
            if (expected.isPresent() && expected.getAsLong() < 0) {
                throw new IllegalArgumentException("Negative expected revision");
            }
            KeySlot slot = reserve(key, proposed);
            Snapshot<T> previous = slot.snapshot();
            Optional<Snapshot<T>> result = Optional.empty();
            if (expected.isEmpty() || expected.getAsLong() == previous.revision()) {
                result = Optional.of(commit(slot, previous, proposed));
            }
            return result;
        } finally {
            order.unlock();
        }
    }

    /**
     * Publishes the snapshot to concurrent readers.
     *
     * <p>The caller holds the order lock and has established a real change.
     * The state lock protects the replacement. Delivery starts only after
     * this method releases that lock, so listeners can read the new state.
     *
     * @param slot the destination slot
     * @param snapshot the new snapshot
     */
    private void store(KeySlot slot, Snapshot<?> snapshot) {
        lock.lock();
        try {
            slot.current = snapshot;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Compares before committing so that a failing equality check leaves state
     * untouched.
     *
     * <p>The caller holds the order lock and has checked any expected
     * revision. A real change advances the revision exactly once before
     * delivery. Once stored, it survives any failure during delivery.
     *
     * @param <T> the value type
     * @param slot the verified reservation
     * @param previous the current snapshot
     * @param proposed the candidate value or empty for removal
     * @return the snapshot after applying the change
     * @throws ArithmeticException if the revision would overflow
     * @throws RuntimeException if comparison throws a runtime exception
     * @throws Error if comparison, delivery or error handling throws an error
     */
    private <T> Snapshot<T> commit(KeySlot slot, Snapshot<T> previous, Optional<T> proposed) {
        Snapshot<T> result = previous;
        if (delivery.changed(previous.value(), proposed)) {
            result = new Snapshot<>(Math.incrementExact(previous.revision()), proposed);
            store(slot, result);
            delivery.notifySubscribers(slot, onError);
        }
        return result;
    }

    /**
     * Releases every subscription, type reservation, value and handler.
     *
     * <p>The caller holds the order lock, which excludes ongoing delivery.
     * The state lock prevents readers from observing partial cleanup.
     * Clearing the handler marks the context closed. A second cleanup
     * has no effect, and no application code runs during either call.
     */
    @SuppressWarnings("PMD.NullAssignment")
    /* package */ void clear() {
        lock.lock();
        try {
            for (KeySlot slot : slots.values()) {
                while (!slot.subscribers.isEmpty()) {
                    slot.subscribers.getFirst().detach();
                }
            }
            slots.clear();
            onError = null;
        } finally {
            lock.unlock();
        }
    }
}

