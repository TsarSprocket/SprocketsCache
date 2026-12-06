package com.tsarsprocket.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

private const val SHARD_BITS = 4
private const val SHARD_COUNT = 1 shl SHARD_BITS

/**
 * Read-through cache that obtains data for a key from a user-supplied suspend data provider.
 *
 * Each instance owns its own internal cache of data and is safe for use from many threads and
 * coroutines at once.
 *
 * @param Key type that uniquely identifies the data requested from the cache. Must be non-null;
 * keys are compared with `equals`/`hashCode`, so implementations must provide a consistent pair.
 * @param Data type of the data retrieved, stored and returned by the cache. Must be non-null;
 * to represent "no data", use a singleton/sentinel value of this type.
 * @property dataProvider suspend function returning the data for the given key. It is the only
 * source of data for the cache.
 */
@OptIn(ExperimentalAtomicApi::class)
class SprocketsCache<Key : Any, Data : Any>(
    private val dataProvider: suspend (key: Key) -> Data,
) {

    /**
     * Immutable snapshot of one shard: stored data and in-flight requests, replaced atomically.
     * The maps share structure between snapshots, so a change costs O(log N), not a full copy.
     */
    private class State<Key : Any, Data : Any>(
        val data: PersistentHashMap<Key, Data>,
        val inFlight: PersistentHashMap<Key, Request<Data>>,
    )

    /** Shared outcome of a single provider request, awaited by the initiator's waiters. */
    private sealed interface Outcome<out Data> {
        class Success<Data>(val data: Data) : Outcome<Data>
        class Failure(val error: Throwable) : Outcome<Nothing>
        data object Abandoned : Outcome<Nothing>
    }

    private class Request<Data>(val outcome: CompletableDeferred<Outcome<Data>> = CompletableDeferred())

    /**
     * Keys are spread over independent shards, each with its own atomic state, so that misses for
     * different keys rarely contend on the same reference. All state of one key lives in one shard.
     */
    private val shards = Array(SHARD_COUNT) {
        AtomicReference(State<Key, Data>(PersistentHashMap(), PersistentHashMap()))
    }

    private fun shardOf(hash: Int): AtomicReference<State<Key, Data>> =
        shards[hash ushr (Int.SIZE_BITS - SHARD_BITS)]

    /**
     * Returns the data for [key]: from the internal cache if present; otherwise from the data
     * provider. Concurrent calls for the same key share a single provider invocation and observe
     * the same outcome (the same data or the same exception). Provider failures are not cached.
     *
     * If the call that runs the provider is cancelled, its request is abandoned: nothing is stored
     * and one of the waiting calls (if any) takes over and invokes the provider again. Cancelling
     * a waiting call affects only that call.
     */
    suspend fun get(key: Key): Data {
        // the key's hashCode() is called once; the same mixed hash picks the shard and the trie path
        val hash = spreadHash(key.hashCode())
        val state = shardOf(hash)
        while(true) {
            val current = state.load()

            current.data.get(key, hash)?.let { return it }

            val existing = current.inFlight.get(key, hash)
            if(existing != null) {
                when(val outcome = existing.outcome.await()) {
                    is Outcome.Success -> return outcome.data
                    is Outcome.Failure -> throw outcome.error
                    Outcome.Abandoned -> continue
                }
            }

            // a cancelled caller must not start (or take over) a provider run
            currentCoroutineContext().ensureActive()

            val request = Request<Data>()
            val registered = State(current.data, current.inFlight.put(key, hash, request))
            if(state.compareAndSet(current, registered)) {
                return runProvider(state, key, hash, request)
            }
        }
    }

    private suspend fun runProvider(
        state: AtomicReference<State<Key, Data>>,
        key: Key,
        hash: Int,
        request: Request<Data>,
    ): Data {
        val data = try {
            dataProvider(key)
        } catch(t: Throwable) {
            if(currentCoroutineContext().isActive) {
                finish(state, key, hash, request, Outcome.Failure(t), stored = null)
            } else {
                finish(state, key, hash, request, Outcome.Abandoned, stored = null)
            }
            throw t
        }
        finish(state, key, hash, request, Outcome.Success(data), stored = data)
        return data
    }

    /**
     * Atomically removes the in-flight request for [key] (storing [stored], if any, in the same
     * step) and then releases everyone waiting for it. Never suspends, so it also runs to the end
     * when the initiator is cancelled.
     */
    private fun finish(
        state: AtomicReference<State<Key, Data>>,
        key: Key,
        hash: Int,
        request: Request<Data>,
        outcome: Outcome<Data>,
        stored: Data?,
    ) {
        while(true) {
            val current = state.load()
            val updated = State(
                data = if(stored != null) current.data.put(key, hash, stored) else current.data,
                inFlight = current.inFlight.remove(key, hash),
            )
            if(state.compareAndSet(current, updated)) break
        }
        request.outcome.complete(outcome)
    }
}
