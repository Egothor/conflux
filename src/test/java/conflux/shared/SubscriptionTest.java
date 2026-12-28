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
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import conflux.Key;

/**
 * Verifies the lifetime of individual listener registrations.
 * Registering the same listener twice must produce independent handles.
 * Closing a later registration during delivery must skip its pending
 * callback while allowing subsequent listeners to run in order.
 */
class SubscriptionTest {
    private final Key<String> key = Key.of("mode", String.class);

    @Test
    void duplicateRegistrationsReceiveIndependentInitialAndChangeNotifications() {
        List<Long> revisions = new ArrayList<>();
        Consumer<Snapshot<String>> listener = snapshot -> revisions.add(snapshot.revision());
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            Subscription first = context.subscribe(key, listener);
            Subscription second = context.subscribe(key, listener);
            assertNotSame(first, second);
            context.publish(key, "A");
            first.close();
            first.close();
            context.publish(key, "B");
            second.close();
            context.publish(key, "C");
            assertEquals(List.of(0L, 0L, 1L, 1L, 2L), revisions);
        }
    }

    @Test
    void closingAnotherSubscriptionBeforeItsTurnSkipsThePendingDelivery() {
        List<String> order = new ArrayList<>();
        AtomicReference<Subscription> later = new AtomicReference<>();
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            context.subscribe(key, snapshot -> {
                order.add("first " + snapshot.revision());
                if (snapshot.revision() == 1) {
                    later.get().close();
                }
            });
            later.set(context.subscribe(key, snapshot -> order.add("second " + snapshot.revision())));
            context.subscribe(key, snapshot -> order.add("third " + snapshot.revision()));
            context.publish(key, "A");
            context.publish(key, "B");
            assertEquals(List.of("first 0", "second 0", "third 0", "first 1", "third 1", "first 2", "third 2"), order);
        }
    }
}
