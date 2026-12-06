package com.tsarsprocket.cache

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.test.fail

/** Key with value-based equality; distinct instances with the same [id] are equal. */
internal data class TestKey(val id: String)

/** Data value with identity-based equality, so that `assertSame` can tell values apart. */
internal class Payload(val label: String) {
    override fun toString(): String = "Payload($label)"
}

internal class TestException(message: String) : Exception(message)

/** Plain (non thread-safe) invocation counters, for the single-threaded tests. */
internal class Counts<K : Any> {
    private val map = mutableMapOf<K, Int>()

    operator fun get(key: K): Int = map[key] ?: 0

    fun increment(key: K): Int {
        val next = get(key) + 1
        map[key] = next
        return next
    }

    val total: Int get() = map.values.sum()
}

/**
 * Test double for the data provider. Counts invocations per key and records the keys it was
 * called with. By default each invocation returns a new [Payload] labelled `"<key id>#<invocation>"`;
 * a test replaces [behavior] to gate, fail or otherwise steer the provider.
 */
internal class FakeProvider {
    val counts = Counts<TestKey>()
    val requestedKeys = mutableListOf<TestKey>()

    /** Called after the invocation has been counted; `invocation` is the 1-based count for the key. */
    var behavior: suspend (key: TestKey, invocation: Int) -> Payload = { key, n -> Payload("${key.id}#$n") }

    val provider: suspend (TestKey) -> Payload = { key ->
        requestedKeys += key
        behavior(key, counts.increment(key))
    }

    fun newCache(): SprocketsCache<TestKey, Payload> = SprocketsCache(provider)
}

/**
 * A caller coroutine whose outcome is captured instead of failing the surrounding test scope, so
 * that expected failures and cancellations can be asserted on.
 */
internal class Call<T> {
    lateinit var job: Job
    var result: Result<T>? = null

    val isDone: Boolean get() = result != null

    fun cancel() = job.cancel()

    fun value(): T = (result ?: fail("call has not completed")).getOrThrow()

    fun error(): Throwable =
        (result ?: fail("call has not completed")).exceptionOrNull() ?: fail("call completed normally")
}

/** Launches [block] in this scope; the outcome (value, failure or cancellation) is captured in the [Call]. */
internal fun <T> CoroutineScope.call(block: suspend () -> T): Call<T> {
    val call = Call<T>()
    call.job = launch { call.result = runCatching { block() } }
    return call
}
