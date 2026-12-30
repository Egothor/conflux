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

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Stores typed values and delivers change notifications within one context.
 *
 * <p>Each context maintains its own association between a key name and
 * its declared class. The first successful write or listener registration
 * establishes that association. A read of an unknown name leaves it free.
 *
 * <p>Individual operations are thread-safe. Writers capture registrations
 * when storing a value and invoke listeners after releasing the context
 * lock. Concurrent writers can invoke the same listener concurrently.
 *
 * @see Ctx#getContext(String)
 * @see Key
 * @see Listener
 * @author Leo Galambos
 */
public final class CtxInstance implements CtxInterface {

    private final Lock lock = new ReentrantLock();
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    /** State shared by a value and its registrations under one name. */
    private static final class Entry {
        private final Class<?> type;
        private final List<WeakReference<Listener<?>>> listeners = new ArrayList<>();
        private Object value;

        private Entry(Class<?> type) {
            this.type = type;
        }

        private void checkType(Key<?> key) {
            if (!type.equals(key.type())) {
                throw new IllegalStateException("Key '" + key.name() + "' already associated with type "
                        + type.getName() + ", requested " + key.type().getName());
            }
        }
    }

    /**
     * Creates a context with no values, type bindings or registrations.
     *
     * <p>Applications obtain named contexts through
     * {@link Ctx#getContext(String)} and use {@link Ctx#INSTANCE} for
     * the default context.
     */
    protected CtxInstance() {
        // Contexts are created by Ctx.
    }

    // The caller holds the context lock until the write or registration is complete.
    private Entry bind(Key<?> key) {
        String name = Objects.requireNonNull(key.name());
        Class<?> type = Objects.requireNonNull(key.type());
        Entry entry = entries.computeIfAbsent(name, ignored -> new Entry(type));
        entry.checkType(key);
        return entry;
    }

    /**
     * Stores a value under the key name and notifies listeners of a change.
     *
     * <p>The write establishes the declared type if the name is unbound.
     * A conflicting type leaves the value and registrations untouched.
     * Every successful write stores the supplied instance. Equality under
     * {@link Objects#deepEquals(Object, Object)} suppresses notification,
     * including for arrays with equal contents.
     *
     * <p>The writing thread calls live listeners in registration order.
     * A removal after storage may leave a callback pending. An exception
     * from a listener propagates to the writer and interrupts delivery.
     * The stored value remains available.
     *
     * @param key the key declaring the type for this name
     * @param value the non-null value to store
     * @param <T> the declared value type
     * @throws IllegalStateException if the name has a different bound type
     * @throws NullPointerException if the key, name, type or value is null
     */
    @Override
    public <T> void put(Key<T> key, T value) {
        Objects.requireNonNull(value);
        Object previous;
        List<WeakReference<Listener<?>>> registrations;
        lock.lock();
        try {
            Entry entry = bind(key);
            previous = entry.value;
            entry.value = value;
            entry.listeners.removeIf(ref -> ref.get() == null);
            // A concurrent remove may let the same name acquire a different type.
            registrations = List.copyOf(entry.listeners);
        } finally {
            lock.unlock();
        }

        if (!Objects.deepEquals(value, previous)) {
            for (WeakReference<Listener<?>> ref : registrations) {
                Listener<?> listener = ref.get();
                if (listener != null) {
                    // bind verified the declared type shared by all captured registrations.
                    @SuppressWarnings("unchecked")
                    Listener<T> typedListener = (Listener<T>) listener;
                    typedListener.valueChanged(value);
                }
            }
        }
    }

    /**
     * Retrieves the value associated with the key name in this context.
     *
     * <p>A read of an unknown name creates no type binding. If only
     * listeners are registered, the declared type must still match
     * their binding before the method returns {@code null}.
     *
     * @param key the key whose declared type must match any bound type
     * @param <T> the declared value type
     * @return the stored value, or {@code null} if no value is present
     * @throws IllegalStateException if the name has a different bound type
     * @throws NullPointerException if the key or its name is null
     */
    @Override
    public <T> T get(Key<T> key) {
        lock.lock();
        try {
            Entry entry = entries.get(Objects.requireNonNull(key.name()));
            T value = null;
            if (entry != null) {
                entry.checkType(key);
                @SuppressWarnings("unchecked")
                T stored = (T) entry.value;
                value = stored;
            }
            return value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Tests whether this context holds a value under the given name.
     *
     * <p>The test uses the name alone. A name reserved by a listener
     * before the first write has no stored value.
     *
     * @param key the key identifying the name to inspect
     * @return {@code true} if a value is present, otherwise {@code false}
     * @throws NullPointerException if the key or its name is null
     */
    @Override
    public boolean contains(Key<?> key) {
        lock.lock();
        try {
            Entry entry = entries.get(Objects.requireNonNull(key.name()));
            return entry != null && entry.value != null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Removes the value, type binding and registrations for a key name.
     *
     * <p>Removal uses the name alone and sends no notification. It also
     * releases a name reserved solely by listeners. A subsequent write
     * or registration may use a different declared type.
     *
     * @param key the key identifying the name to release
     * @return the previous value, or {@code null} if none was stored
     * @throws NullPointerException if the key or its name is null
     */
    @Override
    public Object remove(Key<?> key) {
        lock.lock();
        try {
            Entry removed = entries.remove(Objects.requireNonNull(key.name()));
            return removed == null ? null : removed.value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Releases every key name in this context.
     *
     * <p>Clearing discards all values, bindings and registrations
     * without sending notifications. A writer that already captured
     * its registrations may still complete delivery.
     *
     * @see #remove(Key)
     */
    @Override
    public void clear() {
        lock.lock();
        try {
            entries.clear();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Registers a listener for future changes to the given key name.
     *
     * <p>The first registration can establish the declared type before
     * any write. Registration sends no initial value. Registering the
     * same listener twice gives it two callbacks per change.
     *
     * <p>The context holds a weak reference. Keep a strong reference
     * for as long as the application needs notifications.
     *
     * @param key the key declaring the type for this name
     * @param listener the listener to register, or {@code null} to skip
     * @param <T> the declared value type
     * @throws IllegalStateException if a non-null listener conflicts
     *         with the bound type
     * @throws NullPointerException if the key or name is null, or if
     *         the type is null for a non-null listener
     */
    @Override
    public <T> void addListener(Key<T> key, Listener<T> listener) {
        lock.lock();
        try {
            Objects.requireNonNull(key.name());
            if (listener != null) {
                bind(key).listeners.add(new WeakReference<>(listener));
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Unregisters matching listeners for the given key name.
     *
     * <p>The method compares each captured listener with the argument
     * using equality and removes all matches and cleared references.
     * Registrations added during comparison remain in place.
     *
     * <p>If no registrations or stored value remain, the name becomes
     * available for another type. A stored value retains its binding.
     *
     * @param key the key identifying the name to inspect
     * @param listener the listener to match, or {@code null} to request
     *        cleanup of cleared references
     * @param <T> the declared listener value type
     * @throws NullPointerException if the key or its name is null
     */
    @Override
    public <T> void removeListener(Key<T> key, Listener<T> listener) {
        String name = Objects.requireNonNull(key.name());
        Entry entry;
        List<WeakReference<Listener<?>>> candidates;
        lock.lock();
        try {
            entry = entries.get(name);
            candidates = entry == null ? List.of() : List.copyOf(entry.listeners);
        } finally {
            lock.unlock();
        }
        // Listener equality can call back into this or another context.
        List<WeakReference<Listener<?>>> matches = candidates.stream().filter(ref -> {
            Listener<?> registered = ref.get();
            return registered == null || registered.equals(listener);
        }).toList();
        lock.lock();
        try {
            if (entry != null && entry.equals(entries.get(name))) {
                entry.listeners.removeAll(matches);
                if (entry.value == null && entry.listeners.isEmpty()) {
                    entries.remove(name);
                }
            }
        } finally {
            lock.unlock();
        }
    }
}
