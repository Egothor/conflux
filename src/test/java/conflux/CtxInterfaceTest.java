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
package conflux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class CtxInterfaceTest {

    private final CtxInterface context = new CtxInstance();
    private final Key<Integer> count = Key.of("count", Integer.class);
    private final Key<String> text = Key.of("count", String.class);

    @Test
    void rejectsNullKeysAcrossOperations() {
        assertThrows(NullPointerException.class, () -> context.put(null, 1));
        assertThrows(NullPointerException.class, () -> context.get(null));
        assertThrows(NullPointerException.class, () -> context.contains(null));
        assertThrows(NullPointerException.class, () -> context.remove(null));
        assertThrows(NullPointerException.class, () -> context.addListener(null, null));
        assertThrows(NullPointerException.class, () -> context.removeListener(null, null));
    }

    @Test
    void nullListenerAndFailedWriteDoNotBindName() {
        context.addListener(count, null);
        assertThrows(NullPointerException.class, () -> context.put(count, null));
        assertNull(context.get(count));
        context.put(text, "ready");
        context.addListener(count, null);
        assertEquals("ready", context.get(text));
    }

    @Test
    void containsAndRemoveUseNameEvenForDifferentDeclaredTypes() {
        Listener<Integer> listener = value -> {};
        context.addListener(count, listener);
        assertFalse(context.contains(text));
        context.put(count, 1);
        assertTrue(context.contains(text));
        assertEquals(1, context.remove(text));
        assertFalse(context.contains(count));
        assertNull(context.remove(count));
        context.put(text, "ready");
        Reference.reachabilityFence(listener);
    }

    @Test
    void clearReleasesValuesAndListenerOnlyBindings() {
        Key<Integer> pending = Key.of("pending", Integer.class);
        Listener<Integer> listener = value -> {};
        context.put(count, 1);
        context.addListener(pending, listener);
        context.clear();
        assertNull(context.get(count));
        context.put(text, "ready");
        context.put(Key.of("pending", String.class), "new");
        Reference.reachabilityFence(listener);
    }

    @Test
    void removalPreservesRegistrationCreatedDuringEqualityCheck() {
        var received = new ArrayList<String>();
        Listener<String> replacement = received::add;
        Listener<Integer> original = new Listener<>() {
            @Override
            public void valueChanged(Integer value) {
            }

            @Override
            public boolean equals(Object other) {
                context.clear();
                context.addListener(text, replacement);
                return this == other;
            }

            @Override
            public int hashCode() {
                return System.identityHashCode(this);
            }
        };
        context.addListener(count, original);
        context.removeListener(count, original);
        assertThrows(IllegalStateException.class, () -> context.get(count));
        context.put(text, "new");
        assertEquals(List.of("new"), received);
        Reference.reachabilityFence(replacement);
    }
}
