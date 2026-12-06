# SprocketsCache - Specification

SprocketsCache is a Kotlin Multiplatform read-through cache library. A cache instance obtains data for a key from a user-supplied suspend data provider, stores it in an internal per-instance cache,
and serves later requests for the same key from that cache. It is safe for use from many threads and coroutines at once.

## 1. Module and platform constraints

- Module: `:cache`. Package: `com.tsarsprocket.cache`.
- Targets: Android and iOS (no JVM target).
- All library code lives in `commonMain`, with no platform-specific or JVM-only APIs (no `java.*`, no `synchronized`, no `ConcurrentHashMap`, and so on).
- Allowed dependencies of `commonMain`:
  - the Kotlin standard library;
  - `kotlinx-coroutines-core` (`org.jetbrains.kotlinx:kotlinx-coroutines-core`, version `kotlinx-coroutines` from the version catalog), declared as `implementation`. No coroutines types appear in the
    public API; `suspend` is the only coroutine-related element of it.
- Allowed test dependency of `commonTest`: `kotlinx-coroutines-test` (same version), in addition to `kotlin-test`.
- No other new dependencies or plugins.

## 2. `SprocketsCache` class

### 2.1 Declaration

```kotlin
package com.tsarsprocket.cache

class SprocketsCache<Key : Any, Data : Any>(
    private val dataProvider: suspend (key: Key) -> Data,
) {
  suspend fun get(key: Key): Data
}
```

- Visibility: public. The class is final (not `open`).
- Source location: `cache/src/commonMain/kotlin/com/tsarsprocket/cache/SprocketsCache.kt`.
- `get` is an ordinary public `suspend` member function, not an `operator`.

### 2.2 Type parameters

| Parameter | Bound        | Meaning                                                                                                                                                                 |
|-----------|--------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `Key`     | `Key : Any`  | Uniquely identifies the data requested from the cache. Must be non-null. Keys are compared with `equals`/`hashCode`, so implementations must provide a consistent pair. |
| `Data`    | `Data : Any` | The type of data retrieved, stored and returned by the cache. Must be non-null. To represent "no data", the user supplies a singleton/sentinel value of `Data`.         |

Both type parameters are defined by the user of the class.

### 2.3 Constructor

- A single primary constructor with one required parameter, `dataProvider: suspend (key: Key) -> Data`.
- `dataProvider` returns the data for a given key. It is the only source of data for the cache.
- The constructor has no default values and does no work: it does not invoke the provider.
- The provider is stored in a private property.
- Each instance owns its own internal cache (a mapping from keys to data) and its own bookkeeping of in-flight requests. Instances share no state: no static/global storage. Two instances never see
  each other's data.

### 2.4 `get`

```kotlin
suspend fun get(key: Key): Data
```

Returns the data for `key`, taking it from the instance's internal cache or, if absent there, from the data provider.

#### 2.4.1 Terminology

- **Cache** - the instance's internal mapping from keys to data.
- **Request** - one provider invocation `dataProvider(key)` for a key, plus the shared outcome that is awaited by all calls attached to it.
- **In-flight request** - a request that has been registered for a key and has not yet finished (with data or failure) or been abandoned (see 2.4.5). At most one in-flight request exists per key at
  any moment.
- **Initiator** - the `get` call that registered a request and runs the provider for it, in its own coroutine (the provider runs in the caller's coroutine context, with no additional coroutine
  launched on a cache-owned scope).
- **Waiter** - a `get` call that found an in-flight request for its key and attached to it instead of starting a new one.

#### 2.4.2 Behaviour

A call `get(key)` behaves as follows:

1. **Hit.** If the cache contains data for `key`, `get` returns that data. It does not invoke the provider, and it does not suspend.
2. **Miss with in-flight request.** If the cache has no data for `key` but an in-flight request exists for it, the call becomes a waiter of that request and suspends until the request finishes. It
   never calls the provider itself.
3. **Miss without in-flight request.** Otherwise the call atomically registers a new in-flight request for `key` and becomes its initiator. It invokes `dataProvider(key)`, with the key passed
   unchanged.
4. **Provider returns data.** The initiator stores the data in the cache under `key`, finishes the request with that data, and returns the data. All waiters of the request return that same data (the
   same object reference as returned by the provider). The store and the removal of the in-flight request must happen so that any later `get(key)` finds either the stored data or the in-flight
   request: there is never a moment in which a later call finds neither and starts a redundant request.
5. **Provider fails.** If the provider throws a `Throwable` while the initiator is still active (not cancelled), the request finishes with that failure. Nothing is stored in the cache, and the
   in-flight request is removed. The initiator's `get` throws that exception, and every waiter of the request throws the same exception instance. See 2.4.4.

The decision "hit / join / become initiator" and the registration of the in-flight request must be atomic with respect to other threads: for one key and one cache instance, two calls never both become
initiators of in-flight requests at the same time.

#### 2.4.3 Concurrency guarantees

- **(a) Hits are independent of other operations.** Checking the cache and returning stored data (step 1) does not suspend, does not wait for any lock or request, and is not delayed by any provider
  invocation, nor by calls on other keys or other threads. In particular no lock that is held while a provider runs, or that is held by a miss on another key, may be taken on the hit path. The
  provider is never invoked while any cache-internal lock is held.
- **(b) Single-flight per key.** While a request for a key is in flight, further `get` calls for that key, from any thread or coroutine, attach to it and do not invoke the provider. All attached calls
  (initiator and waiters) observe the same outcome: the same data, or the same exception instance.
- **(c) Parallel requests for different keys.** Requests for different keys run independently and in parallel on the same instance. A pending or slow request for one key does not block, delay or
  serialize hits or requests for other keys.
- Data stored by a completed request is visible to every `get` that starts after the storing request has finished, on any thread.
- The cache makes no ordering or fairness guarantees among waiters.

#### 2.4.4 Failure handling

- A provider failure is **not cached**: the next `get(key)` after a failed request finds neither data nor an in-flight request and starts a new request (calls the provider again).
- All calls attached to the failed request (the initiator and every waiter that attached before the request finished) observe the same `Throwable` instance. The exception is propagated as is: not
  wrapped, not replaced.
- A `CancellationException` thrown by the provider while the initiator is **not** cancelled is an ordinary failure and is handled and propagated like any other `Throwable`, in the same way as in the
  previous bullets (the waiters receive that exception too).
- Errors in one request never affect requests for other keys.

#### 2.4.5 Cancellation

Cancellation is cooperative, as usual for coroutines.

- **Cancelled waiter.** Cancelling the coroutine of a waiter while it waits makes only that call throw `CancellationException`. The in-flight request, its initiator and the other waiters are not
  affected.
- **Cancelled initiator (abandonment).** If the initiator's coroutine is cancelled while it runs the provider (the provider is cancelled with it), the request is **abandoned**:
  - nothing is stored in the cache and no outcome is published: waiters do not observe a `CancellationException` caused by someone else's cancellation, and they are not failed;
  - the in-flight request is removed, and the initiator's `get` throws the exception that ended the provider (normally `CancellationException`);
  - every waiter of the abandoned request starts over from step 1 of 2.4.2 (hit check, join or become initiator). In particular, if waiters remain, exactly one of them becomes the new initiator and
    calls the provider again (the others attach to the new request), so single-flight (2.4.3 b) holds across the takeover;
  - if no waiters remain, nothing remains: the next `get(key)` starts a new request.
- If the provider throws any exception while the initiator is cancelled (not active), this is treated as abandonment, not as a failure.
- If the provider returns data normally, the data is stored and the request finishes with it as in step 4 of 2.4.2, even when the initiator has been cancelled in the meantime: the provider's result is
  valid, and no suspension point lies between the provider returning and the request being finished. The initiator's `get` returns the data in this case.
- Abandonment bookkeeping (removing the in-flight request and releasing waiters) must also happen when the initiator is cancelled, so that no waiter is ever left suspended forever on an abandoned
  request.
- The provider can thus be invoked more than once for one key after an abandonment; it is never invoked concurrently for one key through one cache instance by registered requests (a cancelled provider
  that is still finishing its cancellation is not counted).

#### 2.4.6 Unsupported usage

- **Re-entrancy.** A provider that calls `get` on the same cache instance with the same key (directly or indirectly) waits for its own request and never completes (deadlock). This is unsupported and
  is not detected. Calls for other keys from within the provider are fine.

## 3. Not yet specified (future work)

TTL semantics and expiry, clock source, eviction and size limits (until then the cache grows without bound: an entry stays until the instance is garbage-collected), invalidation/removal API, and a
reaction to re-entrant use are not part of the current specification.
They must not be implemented until specified.
