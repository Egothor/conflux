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

/**
 * Shares typed values and change notifications within one context.
 *
 * <p>Key names identify entries independently in each context. The first
 * successful write or non-null listener registration binds a name to its
 * declared class. Reads, writes and registrations require the same class,
 * even when a listener has reserved the name before the first write.
 *
 * <p>Use {@link #remove(Key)} or {@link #clear()} to release bindings.
 * Removing the last listener also releases a name with no stored value.
 * Individual operations are thread-safe. Coordinate sequences of calls
 * that must act as a unit.
 *
 * @see Key
 * @see Listener
 *
 * @author Leo Galambos
 */
public sealed interface CtxInterface permits Ctx, CtxInstance {

    /**
     * Stores a value and binds the name to the declared type in this context.
     *
     * <p>Every successful write stores the value. Equal values under
     * {@link java.util.Objects#deepEquals(Object, Object)} suppress
     * notification. Otherwise listeners run synchronously in registration
     * order after storage.
     * A callback failure reaches the caller and skips later listeners.
     * The new value remains stored.
     *
     * @param key the key whose declared type must match any existing binding
     * @param value the value to store
     * @param <T> the declared value type
     * @throws IllegalStateException if the name has a different bound type
     * @throws NullPointerException if the key, name, type or value is null
     */
    <T> void put(Key<T> key, T value);

    /**
     * Returns the value stored under the given name in this context.
     *
     * <p>Reading an unknown name leaves it unbound. A listener can bind
     * the name before the first value is stored.
     *
     * @param key the key whose declared type must match any existing binding
     * @param <T> the declared value type
     * @return the stored value, or {@code null} if no value is stored
     * @throws IllegalStateException if the name has a different type,
     *         even when no value is stored
     * @throws NullPointerException if the key or its name is null
     */
    <T> T get(Key<T> key);

    /**
     * Checks whether a value is stored under the given name.
     *
     * <p>Only the name matters for this operation.
     *
     * @param key the key identifying the name
     * @return true if a value is present
     * @throws NullPointerException if the key or its name is null
     */
    boolean contains(Key<?> key);

    /**
     * Removes the value, listeners and type binding without notification.
     *
     * <p>Only the name matters for this operation.
     *
     * @param key the key identifying the name
     * @return the removed value, or {@code null} if absent
     * @throws NullPointerException if the key or its name is null
     */
    Object remove(Key<?> key);

    /**
     * Clears all values, listeners and type bindings in this context.
     *
     * <p>Clearing sends no notifications. Each name becomes available
     * for reuse with any declared type.
     */
    void clear();

    /**
     * Registers a weakly referenced listener for future changes and binds
     * the name to the declared type in this context.
     *
     * <p>Keep a strong reference to the listener while it is needed.
     * Registration sends no initial value. Each registration receives
     * a separate callback for a change.
     *
     * @param key the key whose declared type must match any existing binding
     * @param listener the listener to register, or {@code null} to skip
     * @param <T> the declared value type
     * @throws IllegalStateException if a non-null listener conflicts
     *         with the bound type
     * @throws NullPointerException if the key or name is null, or if
     *         the type is null for a non-null listener
     */
    <T> void addListener(Key<T> key, Listener<T> listener);

    /**
     * Removes matching registrations by equality and clears dead references.
     * If no registrations or value remain, the name becomes available
     * for another type.
     *
     * <p>Only the name matters for this operation.
     *
     * @param key the key identifying the name
     * @param listener the listener to remove, or {@code null} for cleanup
     * @param <T> the declared value type
     * @throws NullPointerException if the key or its name is null
     */
    <T> void removeListener(Key<T> key, Listener<T> listener);
}
