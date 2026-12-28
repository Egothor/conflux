# Shared context reference

The `conflux.shared` package provides a context with an explicit lifetime. Each call to `SharedContext.create(onError)` creates an independent, empty context. A `Key<T>` can address values in several contexts, including a [named context](behaviour.md). Each context owns its own state and subscriptions.

## Keys and snapshots

The exact key name identifies an entry within one context. The first valid operation reserves the declared class for that name until the context closes. This includes reading an absent value, removing it, a conditional write with a stale revision and a subscription whose initial delivery fails. The reservation is atomic. Subsequent operations require the identical `Class` object, even for assignable types.

A `Snapshot<T>` contains a non-negative `long` revision and a non-null `Optional<T>`. Each key starts at revision 0 with an empty value. Every actual change increments that key's revision by one. A change at `Long.MAX_VALUE` throws `ArithmeticException` before updating state or notifying listeners.

| Operation | Result |
| --- | --- |
| `snapshot(key)` | Returns the current snapshot without notifying listeners. |
| `publish(key, value)` | Returns the resulting snapshot. For a populated key, `Objects.deepEquals(newValue, storedValue)` determines equality. An equal write preserves the stored instance and revision and sends no notification. |
| `publishIfRevision(key, expected, value)` | Checks the revision and applies the write atomically. A match returns true, including for an equal value. A mismatch returns false without comparing values, changing the snapshot or notifying listeners. |
| `remove(key)` | Clears a present value and delivers the new empty snapshot. An already empty value retains its revision and triggers no notification. Both cases preserve the type and subscriptions. |
| `subscribe(key, listener)` | Delivers the current snapshot synchronously and returns an independent `Subscription` after successful initial delivery. |

The application owns the published value. Keep it immutable after publication, including the contents of arrays and collections. Snapshots retain the original value reference. Conflux neither copies nor closes values. A saved snapshot remains readable after replacement, removal or context closure.

## Validation

Context operations check closure and callback restrictions first, then arguments, the reserved class and the runtime value type. Only then can they reserve a name or act on its state. Invalid arguments create no reservation and trigger no notification.

| Exception | Condition |
| --- | --- |
| `NullPointerException` | A required argument is null, including the error handler, listener, key, key name, key class or published value. |
| `IllegalArgumentException` | The name is empty or blank, the declared class is primitive or the expected revision is negative. Use boxed types such as `Integer`. |
| `IllegalStateException` | The name has a different reserved class, the context is closed or the operation is forbidden during a callback or comparison. |
| `ClassCastException` | The value fails `key.type().cast(value)`, even when the expected revision is stale. |

## Delivery and failures

Registration and selection of the initial snapshot happen atomically. The subscribing thread delivers that snapshot once, including for an empty key. The writing thread delivers each change after storing it and before returning. Listeners run in registration order for each key. Registering the same listener twice creates two independent subscriptions. Closing a subscription before its turn skips it in that delivery.

An active subscription receives consecutive revisions unless an `Error` interrupts delivery. Failure handling depends on the stage.

| Stage | Effect |
| --- | --- |
| Initial delivery throws `RuntimeException` or `Error` | The new registration is removed. The same failure reaches the subscriber without calling `onError`. |
| A change listener throws `RuntimeException` | The change stays committed. The subscription stays active unless closed. Conflux passes the failure once to `onError` and continues delivery. |
| `onError` throws `RuntimeException` | Delivery continues. Conflux adds the handler failure as a suppressed exception only if it is a different instance, suppression is enabled and the original has no suppressed exceptions. The check and addition are atomic across library calls, including across contexts. |
| A change listener or `onError` throws `Error` | The error reaches the writer and ends delivery of that revision. The state remains committed. Existing subscriptions remain active unless closed. The next change starts with the first active subscription without replaying missed revisions. |
| Value comparison fails | The failure reaches the writer. The previous snapshot remains in place and no notification occurs. |

## Concurrent calls

Writes, registrations, closures and delivery are serialised within each context. A slow listener delays updates to other keys in that context. Reads can see the committed snapshot while delivery is still in progress. Separate contexts can progress concurrently.

The following restrictions apply to the calling thread across all shared contexts during initial delivery, change delivery, `onError` and value comparison. Forbidden calls throw `IllegalStateException` before waiting for another operation.

| Call | Rule |
| --- | --- |
| `snapshot` | Allowed on any open context. Reading a new name reserves its class. |
| `publish`, `publishIfRevision`, `remove`, `subscribe` | Forbidden on every context. |
| `Subscription.close()` | A listener or error handler may close any subscription in its own context. A comparison may only close an already detached subscription with no running listener. For another context, closure is allowed only for a detached subscription with no running listener. |
| `SharedContext.close()` | Forbidden on any open context. Closing an already closed context has no effect. |

Return promptly from listeners and error handlers. Avoid waiting for another write, registration or closure. A custom `equals` must terminate without waiting for another thread. Application code that waits across threads can still create a cycle.

## Ownership and closure

Both forms of `close()` are idempotent. The context retains each listener strongly until its subscription ends, even if the caller discards the handle.

- A listener can close its own subscription immediately. Its current call can finish, but no further call can start.
- An external caller closing a subscription waits for any running call of that listener, even if the listener already detached itself. Closure can finish during subsequent error handling or wait for the entire delivery to finish. A pending error still reaches `onError`.
- Closing the context from outside delivery waits for the entire delivery, including error handling. It removes all subscriptions, clears the stored state and releases the error handler without a final notification. All further context operations except repeated closure throw `IllegalStateException`.

A detached handle releases references to the listener, key and context. The context keeps only the latest snapshot per name and the active subscriptions. Since even an empty entry retains its type and revision, bound the context lifetime when processing an unbounded stream of distinct names.

See [Shared context with revisions](../guide/shared-context.md) for a runnable example.

Documentation owner: Conflux maintainers · Next review: 18 January 2027.
