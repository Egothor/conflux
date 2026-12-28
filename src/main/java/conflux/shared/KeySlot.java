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

import java.util.LinkedList;
import java.util.List;
import java.util.Optional;

/**
 * Holds all state for a reserved name. The context's state lock protects the
 * snapshot. Only the thread holding the order lock can modify the registration
 * list.
 *
 * <p>The context owns the slot from the first valid use of a name until
 * closure. Removing a present value advances the revision while retaining
 * the type and active registrations. Only the latest snapshot is retained.
 */
final class KeySlot {
    /**
     * Records the exact class reserved for the name until closure.
     * All stored values must pass this class's runtime type check.
     */
    /* package */ final Class<?> type;
    /**
     * Retains active registrations in insertion order under the order lock.
     * Each registration has independent identity and lifetime.
     * The linked list releases nodes on removal, so repeated subscriptions
     * leave no oversized backing array when the slot becomes empty.
     */
    /* package */ final List<Registration<?>> subscribers = new LinkedList<>();
    /**
     * Holds the latest snapshot, initially empty at revision zero.
     * Writers replace this reference under both context locks.
     */
    /* package */ Snapshot<?> current = new Snapshot<>(0, Optional.empty());

    /**
     * Reserves a name for one exact class.
     *
     * <p>The new slot starts at revision zero with an empty value and no
     * registrations. The caller publishes it under the state lock.
     *
     * @param type the verified reference type
     */
    /* package */ KeySlot(Class<?> type) {
        this.type = type;
    }

    /**
     * Returns the snapshot for a verified key or a registration on this slot.
     *
     * <p>The caller holds either the state lock or the order lock and
     * has checked the exact class identity. Each proposed value also
     * passes the reserved class's runtime cast before storage. Together
     * these checks justify the unchecked cast of the snapshot.
     *
     * @param <T> the type associated with the caller's key
     * @return the latest snapshot
     */
    @SuppressWarnings("unchecked")
    /* package */ <T> Snapshot<T> snapshot() {
        return (Snapshot<T>) current;
    }
}

