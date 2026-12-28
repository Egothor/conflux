# Shared context with revisions

Use `SharedContext` when a component needs the current value and every subsequent change, or when an editor must detect a stale draft. The component that creates the context owns its lifetime. Pass that instance to producers and consumers within the same application scope.

## Subscribe and observe a removal

With Java 21 and [Conflux on the classpath](../getting-started.md#add-conflux), save this class as `SharedContextExample.java`. Use a build that includes `conflux.shared`.

```java
import conflux.Key;
import conflux.shared.SharedContext;
import conflux.shared.Snapshot;
import conflux.shared.Subscription;

public final class SharedContextExample {
    public static void main(String[] args) {
        Key<String> mode = Key.of("mode", String.class);
        Snapshot<String> saved;
        try (SharedContext context = SharedContext.create(Throwable::printStackTrace)) {
            try (Subscription subscription = context.subscribe(mode, snapshot ->
                    System.out.println(snapshot.revision() + ": "
                            + snapshot.value().orElse("empty")))) {
                saved = context.publish(mode, "active");
                context.remove(mode);
            }
            context.publish(mode, "idle");
        }
        System.out.println("Saved: " + saved.value().orElseThrow());
    }
}
```

Run the class in your application. The expected output is

```text
0: empty
1: active
2: empty
Saved: active
```

The first line appears before `subscribe` returns. Each change runs the listener on the writing thread. Removing the value leaves the subscription active, so the listener sees the empty snapshot at revision 2. Closing the subscription stops delivery before the write of `idle`. The saved snapshot still holds the value from revision 1 after the context closes.

## Reject an outdated edit

Read the snapshot when the user starts editing. Keep its revision with the local draft. On confirmation, pass that revision and the complete replacement value to `publishIfRevision`.

```java
Snapshot<String> base = context.snapshot(mode);
String draft = "paused";
boolean accepted = context.publishIfRevision(mode, base.revision(), draft);
```

If another writer changed the mode after the read, `accepted` is false. Read a fresh snapshot and let the user reconcile the draft before trying again. A successful write of an equal value returns true and leaves the revision unchanged.

For related settings, publish one immutable record under a single key. This gives subscribers a complete update in one revision. Separate keys have independent revisions.

## Hand off work to another thread

Keep listeners short. To update a user interface, store the latest snapshot and schedule work on the thread that owns the display. Return promptly from the listener. If the application combines pending updates, keep a separate latest snapshot per key. A task queued before the subscription closed can still run, so check that it belongs to the current subscription before applying it.

See the [shared context reference](../reference/shared-context.md) for the rules on equality, errors, concurrent calls and cleanup.

Documentation owner: Conflux maintainers · Next review: 18 January 2027.
