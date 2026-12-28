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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import conflux.Key;

/**
 * Checks the state retained by a context after repeated writes and closure.
 * The tests inspect package-private fields to verify that closed handles
 * release references without relying on garbage collection. They also set
 * the revision to {@link Long#MAX_VALUE} to exercise overflow directly.
 */
class DefaultSharedContextTest {
    private final Key<Integer> key = Key.of("counter", Integer.class);

    @Test
    void keepsOnlyTheCurrentSnapshotAndDetachesRetainedHandlesOnClose() {
        DefaultSharedContext context = (DefaultSharedContext) SharedContext.create(Assertions::fail);
        Registration<?> retained;
        Snapshot<Integer> saved;
        try (context) {
            retained = (Registration<?>) context.subscribe(key, snapshot -> {});
            saved = context.publish(key, 0);
            for (int value = 1; value <= 10_000; value++) {
                context.publish(key, value);
            }
            assertEquals(1, context.state.slots.size());
            var slot = context.state.slots.get(key.name());
            assertEquals(new Snapshot<>(10_001, Optional.of(10_000)), slot.current);
            assertEquals(List.of(retained), slot.subscribers);
            assertEquals(new Snapshot<>(10_002, Optional.empty()), context.remove(key));
            assertEquals(new Snapshot<>(10_002, Optional.empty()), slot.current);
            assertEquals(List.of(retained), slot.subscribers);
        }
        assertEquals(new Snapshot<>(1, Optional.of(0)), saved);
        assertTrue(context.state.slots.isEmpty());
        assertNull(context.state.onError);
        assertNull(retained.owner.get());
        assertNull(retained.listener);
        assertNull(retained.slot);
        retained.close();
    }

    @Test
    void maximumRevisionAllowsEqualWritesButRejectsEveryChangeBeforeDelivery() {
        List<Long> revisions = new ArrayList<>();
        try (DefaultSharedContext context = (DefaultSharedContext) SharedContext.create(Assertions::fail)) {
            context.publish(key, 17);
            Snapshot<Integer> maximum = new Snapshot<>(Long.MAX_VALUE, Optional.of(17));
            context.state.slots.get(key.name()).current = maximum;
            try (Subscription ignored = context.subscribe(key, item -> revisions.add(item.revision()))) {
                assertThrows(ArithmeticException.class, () -> context.publish(key, 18));
                assertThrows(ArithmeticException.class, () -> context.publishIfRevision(key, Long.MAX_VALUE, 18));
                assertThrows(ArithmeticException.class, () -> context.remove(key));
                assertEquals(maximum, context.publish(key, 17));
                assertTrue(context.publishIfRevision(key, Long.MAX_VALUE, 17));
                assertEquals(maximum, context.snapshot(key));
                assertEquals(List.of(Long.MAX_VALUE), revisions);
            }
        }
    }
}
