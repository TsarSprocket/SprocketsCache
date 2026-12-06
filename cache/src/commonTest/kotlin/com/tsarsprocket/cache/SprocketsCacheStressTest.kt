package com.tsarsprocket.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

/**
 * Multi-threaded tests of `SprocketsCache.get` (SPEC 2.4.3). They run on real threads
 * (`Dispatchers.Default`), so they do not use virtual time; the real-time timeout only makes a hang
 * fail the test instead of blocking the build.
 */
@OptIn(ExperimentalAtomicApi::class)
class SprocketsCacheStressTest {

    private val timeoutMs = 30_000L

    // CON-01
    @Test
    fun con01_stress_singleCallPerKey() = runTest {
        val keyCount = 8
        val callers = 2000
        withContext(Dispatchers.Default) {
            withTimeout(timeoutMs) {
                val invocations = Array(keyCount) { AtomicInt(0) }
                val cache = SprocketsCache<Int, Payload> { key ->
                    invocations[key].addAndFetch(1)
                    repeat(3) { yield() }
                    Payload("data-$key")
                }

                val results = List(callers) { i ->
                    async {
                        val key = i % keyCount
                        key to cache.get(key)
                    }
                }.awaitAll()

                results.forEach { (key, data) -> assertEquals("data-$key", data.label) }
                results.groupBy({ it.first }, { it.second }).forEach { (key, values) ->
                    values.forEach { assertSame(values.first(), it, "all callers of key $key must get the same data") }
                }
                for(key in 0 until keyCount) {
                    assertEquals(1, invocations[key].load(), "provider invocations for key $key")
                }
            }
        }
    }

    // CON-02
    @Test
    fun con02_stress_hitsDuringPendingRequest() = runTest {
        val hitCallers = 2000
        withContext(Dispatchers.Default) {
            withTimeout(timeoutMs) {
                val gate = CompletableDeferred<Unit>()
                val started = CompletableDeferred<Unit>()
                val invocationsOfC = AtomicInt(0)
                val cache = SprocketsCache<String, Payload> { key ->
                    if(key == "a") {
                        started.complete(Unit)
                        gate.await()
                    } else {
                        invocationsOfC.addAndFetch(1)
                    }
                    Payload("data-$key")
                }
                val dataC = cache.get("c")

                val pendingA = async { cache.get("a") }
                started.await()

                val hits = List(hitCallers) { async { cache.get("c") } }.awaitAll()

                // all hits completed while the request for "a" is still pending
                assertFalse(pendingA.isCompleted)
                assertFalse(gate.isCompleted)
                hits.forEach { assertSame(dataC, it) }
                assertEquals(1, invocationsOfC.load())

                gate.complete(Unit)
                assertEquals("data-a", pendingA.await().label)
            }
        }
    }

    // CON-03
    @Test
    fun con03_stress_failuresAndRetries() = runTest {
        val keyCount = 4
        val callersPerKey = 500
        withContext(Dispatchers.Default) {
            withTimeout(timeoutMs) {
                val failures = Array(keyCount) { TestException("first request of key $it fails") }
                val invocations = Array(keyCount) { AtomicInt(0) }
                val inFlight = Array(keyCount) { AtomicInt(0) }
                val overlaps = AtomicInt(0)
                val cache = SprocketsCache<Int, Payload> { key ->
                    val n = invocations[key].addAndFetch(1)
                    if(inFlight[key].addAndFetch(1) > 1) overlaps.addAndFetch(1)
                    try {
                        repeat(3) { yield() }
                        if(n == 1) throw failures[key]
                        Payload("data-$key")
                    } finally {
                        inFlight[key].addAndFetch(-1)
                    }
                }

                val outcomes = List(keyCount * callersPerKey) { i ->
                    val key = i % keyCount
                    async { key to runCatching { cache.get(key) } }
                }.awaitAll()

                outcomes.forEach { (key, outcome) ->
                    val error = outcome.exceptionOrNull()
                    if(error != null) {
                        assertSame(failures[key], error, "a failed call must observe the failure of its request")
                    } else {
                        assertEquals("data-$key", outcome.getOrThrow().label)
                    }
                }

                for(key in 0 until keyCount) {
                    // every key ends up cached with the correct data (a retry if no caller got it)
                    val data = cache.get(key)
                    assertEquals("data-$key", data.label)
                    assertSame(data, cache.get(key))
                    // exactly the failing request and one successful request
                    assertEquals(2, invocations[key].load(), "provider invocations for key $key")
                }
                assertEquals(0, overlaps.load(), "provider invocations for one key must never overlap")
            }
        }
    }
}
