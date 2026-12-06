package com.tsarsprocket.cache

/**
 * Read-through cache that obtains data for a key from a user-supplied suspend data provider.
 *
 * @param Key type that uniquely identifies the data requested from the cache. Must be non-null;
 * keys are compared with `equals`/`hashCode`, so implementations must provide a consistent pair.
 * @param Data type of the data retrieved, stored and returned by the cache. Must be non-null;
 * to represent "no data", use a singleton/sentinel value of this type.
 * @property dataProvider suspend function returning the data for the given key. It is the only
 * source of data for the cache.
 */
class SprocketsCache<Key : Any, Data : Any>(
    private val dataProvider: suspend (key: Key) -> Data,
)
