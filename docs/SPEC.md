# SprocketsCache - Specification

SprocketsCache is a Kotlin Multiplatform read-through cache library. A cache instance obtains data for a key from a user-supplied suspend data provider.

## 1. Module and platform constraints

- Module: `:cache`. Package: `com.tsarsprocket.cache`.
- Targets: Android and iOS (no JVM target).
- All library code lives in `commonMain`. It uses only the Kotlin standard library, with no platform-specific or JVM-only APIs.

## 2. `SprocketsCache` class

### 2.1 Declaration

```kotlin
package com.tsarsprocket.cache

class SprocketsCache<Key : Any, Data : Any>(
    private val dataProvider: suspend (key: Key) -> Data,
)
```

- Visibility: public. The class is final (not `open`).
- Source location: `cache/src/commonMain/kotlin/com/tsarsprocket/cache/SprocketsCache.kt`.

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
- The provider is stored in a private property for use by later functionality.

### 2.4 Public members

- At this stage the class has **no public members** besides its constructor. It is a skeleton, and retrieval, storage and TTL are specified in later revisions of this document.
- Consequently the class's behaviour is not observable and is not covered by automated tests at this stage (see `TEST-SPEC.md`).

## 3. Not yet specified (future work)

TTL semantics, clock source, retrieval API, storage and eviction, concurrent access (single-flight), caching of provider failures, and cancellation behaviour are not part of the current specification.
They must not be implemented until specified.
