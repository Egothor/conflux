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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import conflux.Ctx;
import conflux.CtxInterface;
import conflux.Key;

/**
 * Checks the public contract for independent contexts and typed keys.
 * Each case uses a fresh context. The tests distinguish valid operations
 * that reserve a name from rejected arguments, and verify that equal
 * writes preserve both the stored instance and its revision.
 */
class SharedContextTest {
    private final Key<String> key = Key.of("mode", String.class);

    @Test
    void separatesBothContextsAndTheNamedContext() {
        String name = UUID.randomUUID().toString();
        CtxInterface legacy = Ctx.INSTANCE.getContext(name);
        Key<Integer> number = Key.of(key.name(), Integer.class);
        try (SharedContext second = SharedContext.create(Assertions::fail)) {
            legacy.put(key, "legacy");
            second.publish(number, 17);
            try (SharedContext first = SharedContext.create(Assertions::fail)) {
                first.publish(key, "first");
                assertEquals(Optional.of("first"), first.snapshot(key).value());
                assertEquals(Optional.of(17), second.snapshot(number).value());
                assertEquals("legacy", legacy.get(key));
            }
            assertEquals(Optional.of(17), second.snapshot(number).value());
            assertEquals("legacy", legacy.get(key));
        } finally {
            Ctx.INSTANCE.removeContext(name);
        }
    }

    @Test
    void everyValidFirstOperationReservesTheExactClassUntilClose() {
        List<Consumer<SharedContext>> operations = List.of(
                context -> context.snapshot(key),
                context -> context.subscribe(key, snapshot -> {}).close(),
                context -> context.publish(key, "active"),
                context -> assertTrue(context.publishIfRevision(key, 0, "active")),
                context -> assertFalse(context.publishIfRevision(key, 1, "active")),
                context -> context.remove(key));
        for (Consumer<SharedContext> first : operations) {
            try (SharedContext context = SharedContext.create(Assertions::fail)) {
                first.accept(context);
                assertConflicts(context);
                context.remove(key);
                assertConflicts(context);
            }
        }
    }

    private void assertConflicts(SharedContext context) {
        Key<CharSequence> conflicting = Key.of(key.name(), CharSequence.class);
        assertAll(
                () -> assertThrows(IllegalStateException.class, () -> context.snapshot(conflicting)),
                () -> assertThrows(IllegalStateException.class, () -> context.remove(conflicting)),
                () -> assertThrows(IllegalStateException.class, () -> context.subscribe(conflicting, item -> {})),
                () -> assertThrows(IllegalStateException.class, () -> context.publish(conflicting, "active")),
                () -> assertThrows(IllegalStateException.class,
                        () -> context.publishIfRevision(conflicting, 99, "active")));
    }

    @Test
    void invalidArgumentsNeverReserveTheName() {
        assertThrows(NullPointerException.class, () -> SharedContext.create(null));
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            assertAll(
                    () -> assertThrows(NullPointerException.class, () -> context.snapshot(null)),
                    () -> assertThrows(NullPointerException.class, () -> context.remove(null)),
                    () -> assertThrows(NullPointerException.class, () -> context.subscribe(null, item -> {})),
                    () -> assertThrows(NullPointerException.class, () -> context.publish(null, "active")),
                    () -> assertThrows(NullPointerException.class, () -> context.publishIfRevision(null, 0, "active")),
                    () -> assertThrows(NullPointerException.class, () -> context.subscribe(key, null)),
                    () -> assertThrows(NullPointerException.class, () -> context.publish(key, null)),
                    () -> assertThrows(NullPointerException.class, () -> context.publishIfRevision(key, 0, null)),
                    () -> assertThrows(NullPointerException.class, () -> context.snapshot(Key.of(null, String.class))),
                    () -> assertThrows(NullPointerException.class, () -> context.snapshot(Key.of(key.name(), null))),
                    () -> assertThrows(IllegalArgumentException.class, () -> context.publishIfRevision(key, -1, "a")),
                    () -> assertThrows(IllegalArgumentException.class, () -> context.snapshot(Key.of("", String.class))),
                    () -> assertThrows(IllegalArgumentException.class, () -> context.snapshot(Key.of(" \t", String.class))),
                    () -> assertThrows(IllegalArgumentException.class, () -> context.snapshot(Key.of(key.name(), int.class))));
            assertEquals(0, context.snapshot(Key.of(key.name(), Integer.class)).revision());
        }
    }

    /**
     * Verifies runtime validation when an unchecked cast widens the key's
     * static type while preserving its declared runtime class.
     *
     * <p>An incompatible value must fail even with a stale revision. The
     * failed writes leave the name available to a different class. Once
     * that class is reserved, a type conflict takes precedence over a
     * failed cast, and a null argument takes precedence over both.
     */
    @Test
    void checksRawValuesBeforeRevisionAndAfterTypeConflict() {
        @SuppressWarnings("unchecked")
        Key<Object> raw = (Key<Object>) (Key<?>) key;
        try (SharedContext context = SharedContext.create(Assertions::fail)) {
            assertThrows(ClassCastException.class, () -> context.publish(raw, 1));
            assertThrows(ClassCastException.class, () -> context.publishIfRevision(raw, 99, 1));
            Key<Integer> number = Key.of(key.name(), Integer.class);
            context.publish(number, 7);
            assertEquals(1, context.snapshot(number).revision());
            assertThrows(IllegalStateException.class, () -> context.publish(raw, 1));
            assertThrows(NullPointerException.class, () -> context.publish(raw, null));
            assertEquals(new Snapshot<>(1, Optional.of(7)), context.snapshot(number));
        }
    }

    @Test
    void reportsOnlyActualChangesIncludingRemovalAndReinsertion() {
        List<Snapshot<String>> received = new ArrayList<>();
        try (SharedContext context = SharedContext.create(Assertions::fail);
                Subscription ignored = context.subscribe(key, received::add)) {
            Snapshot<String> initial = new Snapshot<>(0, Optional.empty());
            Snapshot<String> first = new Snapshot<>(1, Optional.of("A"));
            Snapshot<String> removed = new Snapshot<>(2, Optional.empty());
            Snapshot<String> last = new Snapshot<>(3, Optional.of("B"));
            assertEquals(initial, context.snapshot(key));
            assertEquals(first, context.publish(key, "A"));
            assertEquals(first, context.publish(key, "A"));
            assertEquals(removed, context.remove(key));
            assertEquals(removed, context.remove(key));
            assertFalse(context.publishIfRevision(key, 1, "B"));
            assertEquals(removed, context.snapshot(key));
            assertTrue(context.publishIfRevision(key, 2, "B"));
            assertEquals(last, context.snapshot(key));
            assertEquals(List.of(initial, first, removed, last), received);
        }
    }

    @Test
    void equalArraysPreserveIdentityAndSucceedConditionallyWithoutNotification() {
        Key<int[]> arrays = Key.of("numbers", int[].class);
        int[] original = {1, 2};
        List<Long> revisions = new ArrayList<>();
        try (SharedContext context = SharedContext.create(Assertions::fail);
                Subscription ignored = context.subscribe(arrays, item -> revisions.add(item.revision()))) {
            context.publish(arrays, original);
            assertSame(original, context.publish(arrays, new int[]{1, 2}).value().orElseThrow());
            assertTrue(context.publishIfRevision(arrays, 1, new int[]{1, 2}));
            assertSame(original, context.snapshot(arrays).value().orElseThrow());
            assertEquals(List.of(0L, 1L), revisions);
        }
    }

    @Test
    void closedContextRejectsAllOperationsBeforeArgumentValidation() {
        List<Snapshot<String>> received = new ArrayList<>();
        SharedContext context = SharedContext.create(Assertions::fail);
        Subscription subscription = context.subscribe(key, received::add);
        context.close();
        context.close();
        assertAll(
                () -> assertThrows(IllegalStateException.class, () -> context.snapshot(key)),
                () -> assertThrows(IllegalStateException.class, () -> context.publish(key, "active")),
                () -> assertThrows(IllegalStateException.class, () -> context.publishIfRevision(key, 0, "active")),
                () -> assertThrows(IllegalStateException.class, () -> context.remove(key)),
                () -> assertThrows(IllegalStateException.class, () -> context.subscribe(key, received::add)),
                () -> assertThrows(IllegalStateException.class, () -> context.snapshot(null)));
        subscription.close();
        assertEquals(List.of(new Snapshot<>(0, Optional.empty())), received);
    }
}
