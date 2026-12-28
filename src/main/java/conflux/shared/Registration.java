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

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Represents one subscription and its independently closable handle.
 *
 * <p>The slot retains this registration while it is active. The handle
 * holds its listener, slot and owning context until detachment. The order
 * lock protects these references during delivery and removal. Atomic
 * ownership lets an external caller locate that lock before acquiring it.
 *
 * <p>A listener may detach itself before returning. During that interval
 * only the in-flight lock identifies the running invocation. This allows
 * another caller to wait without retaining the context or its values.
 * Once the invocation ends the detached handle releases that lock too.
 *
 * @param <T> the value type of the registered key
 */
final class Registration<T> implements Subscription {
    /**
     * Identifies the owning context until detachment. Clearing this
     * reference publishes the preceding release of the slot and listener.
     */
    /* package */ final AtomicReference<DefaultSharedContext> owner;
    /**
     * Identifies the order lock while the listener is running. It remains
     * available after self-closure until the invocation exits.
     */
    private final AtomicReference<ReentrantLock> inFlight = new AtomicReference<>();
    /**
     * Identifies the reserved name while the handle remains attached.
     * Only the thread holding the order lock may access this reference.
     */
    /* package */ KeySlot slot;
    /**
     * Retains the application callback until detachment. The order lock
     * protects invocation and release of this reference.
     */
    /* package */ Consumer<? super Snapshot<T>> listener;

    /**
     * Binds a listener to its validated slot.
     *
     * <p>The caller holds the order lock and has verified the key's
     * declared class. It must link this registration to the slot before
     * attempting initial delivery.
     *
     * @param context the owning context
     * @param slot the reserved name's state
     * @param listener the recipient of snapshots
     */
    /* package */ Registration(DefaultSharedContext context, KeySlot slot, Consumer<? super Snapshot<T>> listener) {
        owner = new AtomicReference<>(context);
        this.slot = slot;
        this.listener = listener;
    }

    /**
     * Delivers the slot's current snapshot on the calling thread.
     *
     * <p>The caller holds the order lock, has verified that this handle
     * is active and has established the callback guard. The in-flight
     * marker remains visible through self-closure and is cleared even
     * when the listener fails. The caller decides how to report failure.
     *
     * @throws RuntimeException if the listener throws a runtime exception
     * @throws Error if the listener throws an error
     */
    /* package */ void deliver() {
        inFlight.set(owner.get().state.order);
        try {
            listener.accept(slot.snapshot());
        } finally {
            inFlight.set(null);
        }
    }

    /**
     * Detaches an active registration and releases its owned references.
     *
     * <p>The caller holds the order lock and must invoke this method only
     * once. The owner is cleared last so that observing a detached handle
     * also establishes visibility of the preceding cleanup. An invocation
     * already in progress retains its separate completion marker.
     */
    @SuppressWarnings("PMD.NullAssignment")
    /* package */ void detach() {
        slot.subscribers.remove(this);
        listener = null;
        slot = null;
        owner.set(null);
    }

    /**
     * Detaches this subscription and waits for an ongoing invocation when
     * called externally.
     *
     * <p>A listener can detach itself immediately because the context's
     * order lock is reentrant. An external caller waits for release of
     * that lock, including after self-closure. Once detached and idle,
     * repeated closure has no effect.
     *
     * <p>The handle borrows the context only to locate its order lock.
     * The caller owns the context and decides when to close it.
     *
     * @throws IllegalStateException if the caller is a foreign callback or a
     *         value comparison attempting to close an active registration
     */
    @Override
    @SuppressWarnings("PMD.CloseResource")
    public void close() {
        DefaultSharedContext context = owner.get();
        ReentrantLock order = context == null ? inFlight.get() : context.state.order;
        if (order != null) {
            Delivery.checkSubscriptionClose(order);
            order.lock();
            try {
                if (owner.get() != null) {
                    detach();
                }
            } finally {
                order.unlock();
            }
        }
    }
}

