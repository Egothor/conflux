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

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Coordinates callback and comparison rules for one context.
 *
 * <p>Each instance borrows its context's order lock as an identity token.
 * The caller holds that lock throughout a batch, and releases the state
 * lock before entering user code. The shared thread-local marker prevents
 * recursive mutations across contexts without blocking other threads.
 *
 * <p>The marker covers initial delivery, change delivery, error handling
 * and value comparison. Every exit path clears it. The context owns all
 * registrations and the error handler. Delivery borrows them only for the
 * duration of the relevant call.
 */
final class Delivery {
    /**
     * Identifies the current application call across all shared contexts.
     * A non-null marker identifies a callback or comparison in progress.
     */
    private static final ThreadLocal<Call> ACTIVE = new ThreadLocal<>();
    /**
     * Serializes the check and attachment of suppressed failures across
     * contexts that may encounter the same exception instance.
     */
    private static final ReentrantLock SUPPRESSION = new ReentrantLock();

    /**
     * Identifies the owning context for callback restrictions.
     * Delivery borrows this lock without acquiring it independently.
     */
    private final ReentrantLock order;

    /**
     * Identifies the active application call on the current thread.
     *
     * <p>The order lock serves as an identity token. The marker needs no
     * reference to the context or its stored values.
     *
     * @param order the lock identifying the active context
     * @param comparing true during value comparison, false during delivery
     */
    private record Call(ReentrantLock order, boolean comparing) {
    }

    /**
     * Binds delivery to the context's order lock.
     *
     * <p>The context supplies a unique lock for its lifetime. Delivery
     * uses its identity to distinguish local subscription closure from
     * attempts to close a subscription in another context.
     *
     * @param order the lock identifying the context
     */
    /* package */ Delivery(ReentrantLock order) {
        this.order = order;
    }

    /**
     * Rejects cross-context closure and mutation during comparison before
     * taking a lock.
     *
     * <p>The caller has identified a live registration or a listener
     * still running after self-closure. A local listener or error handler
     * may close it. A comparison cannot close an active registration.
     *
     * @param order the order lock of the live or still executing registration
     * @throws IllegalStateException if closure would violate the callback
     *         rules
     */
    /* package */ static void checkSubscriptionClose(ReentrantLock order) {
        Call call = ACTIVE.get();
        if (call != null && (call.comparing() || !call.order().equals(order))) {
            throw new IllegalStateException("Cannot close this subscription from the current callback");
        }
    }

    /**
     * Rejects changes and registrations from application callbacks.
     *
     * <p>Check this before acquiring a context's order lock. The marker
     * applies across all instances, so a callback cannot wait on a second
     * context whose listener is trying to enter the first.
     *
     * @throws IllegalStateException if the thread is delivering a snapshot,
     *         handling a listener failure or comparing values
     */
    /* package */ static void checkMutation() {
        if (ACTIVE.get() != null) {
            throw new IllegalStateException("Cannot modify a shared context from a callback or comparison");
        }
    }

    /**
     * Rolls back only the registration when initial delivery fails. A
     * concurrent reader may already have observed the reserved type.
     *
     * <p>The caller holds the order lock and has already linked the
     * registration to its slot. Initial delivery runs synchronously.
     * Its failures bypass the error handler and reach the caller.
     *
     * @param registration the newly added recipient
     * @throws RuntimeException if the listener throws a runtime exception
     * @throws Error if the listener throws an error
     */
    /* package */ void initialize(Registration<?> registration) {
        boolean delivered = false;
        ACTIVE.set(new Call(order, false));
        try {
            registration.deliver();
            delivered = true;
        } finally {
            ACTIVE.remove();
            if (!delivered) {
                registration.detach();
            }
        }
    }

    /**
     * Runs user-defined equality outside the state lock with the proposed
     * value first.
     *
     * <p>The caller holds the order lock. Two empty values are equal,
     * and a transition between empty and present always changes state.
     * Only two present values require a guarded deep comparison.
     *
     * @param stored the current value
     * @param proposed the candidate
     * @return true if the values differ
     * @throws RuntimeException if comparison throws a runtime exception
     * @throws Error if comparison throws an error
     */
    /* package */ boolean changed(Optional<?> stored, Optional<?> proposed) {
        boolean different = stored.isPresent() != proposed.isPresent();
        if (stored.isPresent() && proposed.isPresent()) {
            ACTIVE.set(new Call(order, true));
            try {
                different = !Objects.deepEquals(proposed.orElseThrow(), stored.orElseThrow());
            } finally {
                ACTIVE.remove();
            }
        }
        return different;
    }

    /**
     * Uses a stable list because earlier listeners may detach later
     * registrations.
     *
     * <p>The caller holds the order lock and has committed the snapshot.
     * Candidates are visited in registration order. A detached recipient
     * is skipped. Runtime failures leave later recipients eligible.
     * An error interrupts the batch without rolling back the change.
     *
     * <p>The candidate list borrows the registrations for this batch.
     * Their owners retain responsibility for closing the handles.
     *
     * @param slot the slot whose snapshot has just changed
     * @param onError the handler for listener failures
     * @throws Error if a listener or the handler throws an error
     */
    @SuppressWarnings("PMD.CloseResource")
    /* package */ void notifySubscribers(KeySlot slot, Consumer<? super RuntimeException> onError) {
        ACTIVE.set(new Call(order, false));
        try {
            for (Registration<?> registration : List.copyOf(slot.subscribers)) {
                if (registration.owner.get() != null) {
                    deliverChange(registration, onError);
                }
            }
        } finally {
            ACTIVE.remove();
        }
    }

    /**
     * Isolates runtime failures while allowing errors to stop the batch.
     *
     * <p>The caller holds the order lock and has marked this thread as
     * delivering. A listener failure reaches the handler exactly once,
     * even after self-closure. A runtime failure in the handler may be
     * retained as a suppressed exception on the original failure.
     *
     * <p>Application callbacks can throw any subtype of
     * {@link RuntimeException}. The delivery contract requires handling
     * the entire category so that later recipients still receive the change.
     *
     * @param registration an active recipient
     * @param onError the handler for listener failures
     * @throws Error if the recipient or handler throws an error
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException")
    private static void deliverChange(Registration<?> registration, Consumer<? super RuntimeException> onError) {
        try {
            registration.deliver();
        } catch (RuntimeException failure) {
            try {
                onError.accept(failure);
            } catch (RuntimeException secondary) {
                recordFailure(failure, secondary);
            }
        }
    }

    /**
     * Keeps at most one secondary failure even when many contexts reuse the
     * same exception. The lock covers only final methods of Throwable and
     * never application callbacks.
     *
     * <p>The lock makes the check and attachment atomic across contexts.
     * Existing suppressed exceptions take precedence. The identity check
     * matches the self-suppression rule of {@link Throwable#addSuppressed}
     * even if a custom exception overrides {@code equals}. If suppression
     * is disabled, the original exception remains unchanged.
     *
     * @param failure the original listener failure
     * @param secondary the handler failure
     */
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    private static void recordFailure(RuntimeException failure, RuntimeException secondary) {
        SUPPRESSION.lock();
        try {
            if (failure != secondary && failure.getSuppressed().length == 0) {
                failure.addSuppressed(secondary);
            }
        } finally {
            SUPPRESSION.unlock();
        }
    }

}

