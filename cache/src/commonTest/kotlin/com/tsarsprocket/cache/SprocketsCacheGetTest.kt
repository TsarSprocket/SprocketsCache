@file:OptIn(ExperimentalCoroutinesApi::class)

package com.tsarsprocket.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Tests of `SprocketsCache.get`: basic flow, failures, single-flight and parallel keys (SPEC 2.3, 2.4.2 - 2.4.4). */
class SprocketsCacheGetTest {

    private val k = TestKey("k")
    private val a = TestKey("a")
    private val b = TestKey("b")
    private val c = TestKey("c")

    // ---------------------------------------------------------------- Basic flow

    // GET-01
    @Test
    fun get01_miss_callsProvider() = runTest {
        val fake = FakeProvider()
        val expected = Payload("expected")
        fake.behavior = { _, _ -> expected }
        val cache = fake.newCache()

        val result = cache.get(k)

        assertSame(expected, result)
        assertEquals(1, fake.counts[k])
        assertEquals(1, fake.requestedKeys.size)
        assertSame(k, fake.requestedKeys.single())
    }

    // GET-02
    @Test
    fun get02_hit_returnsStoredData() = runTest {
        val fake = FakeProvider()
        val cache = fake.newCache()

        val first = cache.get(k)
        val second = cache.get(k)

        assertSame(first, second)
        assertEquals(1, fake.counts[k])
    }

    // GET-03
    @Test
    fun get03_differentKeys_cachedSeparately() = runTest {
        val fake = FakeProvider()
        val cache = fake.newCache()

        val dataA = cache.get(a)
        val dataB = cache.get(b)
        assertNotSame(dataA, dataB)

        assertSame(dataA, cache.get(a))
        assertSame(dataB, cache.get(b))
        assertEquals("a#1", dataA.label)
        assertEquals("b#1", dataB.label)
        assertEquals(1, fake.counts[a])
        assertEquals(1, fake.counts[b])
        assertEquals(2, fake.counts.total)
    }

    // GET-04
    @Test
    fun get04_keysCompareByEquality() = runTest {
        val fake = FakeProvider()
        val cache = fake.newCache()
        val key1 = TestKey("same")
        val key2 = TestKey("same")
        assertNotSame(key1, key2)

        val first = cache.get(key1)
        val second = cache.get(key2)

        assertSame(first, second)
        assertEquals(1, fake.counts.total)
    }

    // GET-05
    @Test
    fun get05_instancesAreIndependent() = runTest {
        val fake = FakeProvider()
        val cache1 = fake.newCache()
        val cache2 = fake.newCache()

        val data1 = cache1.get(k)
        val data2 = cache2.get(k)

        assertNotSame(data1, data2)
        assertEquals(2, fake.counts[k])

        // a hit in one instance does not affect the other
        assertSame(data1, cache1.get(k))
        assertSame(data2, cache2.get(k))
        assertEquals(2, fake.counts[k])
    }

    // GET-06
    @Test
    fun get06_constructor_doesNotCallProvider() = runTest {
        val fake = FakeProvider()

        fake.newCache()

        assertEquals(0, fake.counts.total)
    }

    // ---------------------------------------------------------------- Provider failure

    // ERR-01
    @Test
    fun err01_failure_propagatesSameException() = runTest {
        val fake = FakeProvider()
        val e = TestException("boom")
        fake.behavior = { _, _ -> throw e }
        val cache = fake.newCache()

        val thrown = assertFailsWith<TestException> { cache.get(k) }

        assertSame(e, thrown)
    }

    // ERR-02
    @Test
    fun err02_failure_isNotCached() = runTest {
        val fake = FakeProvider()
        val e = TestException("boom")
        fake.behavior = { _, n -> if(n == 1) throw e else Payload("ok#$n") }
        val cache = fake.newCache()

        assertFailsWith<TestException> { cache.get(k) }
        assertEquals(1, fake.counts[k])

        val data = cache.get(k)
        assertEquals(2, fake.counts[k])
        assertEquals("ok#2", data.label)

        assertSame(data, cache.get(k))
        assertEquals(2, fake.counts[k])
    }

    // ERR-03
    @Test
    fun err03_failure_doesNotAffectOtherKeys() = runTest {
        val fake = FakeProvider()
        fake.behavior = { key, n -> if(key == a) throw TestException("a failed") else Payload("${key.id}#$n") }
        val cache = fake.newCache()
        val dataC = cache.get(c)

        assertFailsWith<TestException> { cache.get(a) }
        val dataB = cache.get(b)

        assertEquals("b#1", dataB.label)
        assertSame(dataC, cache.get(c))
        assertEquals(1, fake.counts[c])
    }

    // ERR-04
    @Test
    fun err04_providerCancellationException_isFailure() = runTest {
        val fake = FakeProvider()
        val gate = CompletableDeferred<Unit>()
        val ce = CancellationException("thrown by the provider")
        var failWith: Throwable? = ce
        fake.behavior = { _, n ->
            gate.await()
            failWith?.let { throw it }
            Payload("ok#$n")
        }
        val cache = fake.newCache()

        val calls = List(3) { call { cache.get(k) } }
        runCurrent()
        assertEquals(1, fake.counts[k])
        assertTrue(calls.none { it.isDone })

        gate.complete(Unit)
        runCurrent()

        calls.forEach {
            assertTrue(it.isDone)
            assertSame(ce, it.error())
            assertFalse(it.job.isCancelled, "caller coroutine must not be cancelled")
        }
        assertEquals(1, fake.counts[k])

        failWith = null
        val data = cache.get(k)
        assertEquals(2, fake.counts[k])
        assertEquals("ok#2", data.label)
    }

    // ---------------------------------------------------------------- Single-flight

    // SF-01
    @Test
    fun sf01_concurrentSameKey_singleCall() = runTest {
        val fake = FakeProvider()
        val gate = CompletableDeferred<Unit>()
        fake.behavior = { key, n ->
            gate.await()
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()

        val first = call { cache.get(k) }
        runCurrent()
        assertEquals(1, fake.counts[k])

        val others = List(4) {
            call { cache.get(k) }.also { runCurrent() } // staggered
        }
        assertEquals(1, fake.counts[k])
        assertFalse(first.isDone)
        assertTrue(others.none { it.isDone })

        gate.complete(Unit)
        runCurrent()

        val data = first.value()
        others.forEach { assertSame(data, it.value()) }
        assertEquals(1, fake.counts[k])
        assertSame(data, cache.get(k))
        assertEquals(1, fake.counts[k])
    }

    // SF-02
    @Test
    fun sf02_concurrentSameKey_sharedFailure() = runTest {
        val fake = FakeProvider()
        val gate = CompletableDeferred<Unit>()
        val e = TestException("shared failure")
        fake.behavior = { _, _ ->
            gate.await()
            throw e
        }
        val cache = fake.newCache()

        val first = call { cache.get(k) }
        runCurrent()
        val others = List(4) {
            call { cache.get(k) }.also { runCurrent() }
        }
        assertEquals(1, fake.counts[k])

        gate.complete(Unit)
        runCurrent()

        assertEquals(1, fake.counts[k])
        assertSame(e, first.error())
        others.forEach { assertSame(e, it.error()) }
    }

    // SF-03
    @Test
    fun sf03_afterCompletion_newCallIsHit() = runTest {
        val fake = FakeProvider()
        val gate = CompletableDeferred<Unit>()
        fake.behavior = { key, n ->
            gate.await()
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()
        val attached = List(3) { call { cache.get(k) } }
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        val data = attached.first().value()

        val late = call { cache.get(k) }
        runCurrent()

        assertSame(data, late.value())
        assertEquals(1, fake.counts[k])
    }

    // SF-04
    @Test
    fun sf04_afterFailure_newCallStartsRequest() = runTest {
        val fake = FakeProvider()
        val gate = CompletableDeferred<Unit>()
        val e = TestException("first request fails")
        fake.behavior = { _, n ->
            if(n == 1) {
                gate.await()
                throw e
            }
            Payload("ok#$n")
        }
        val cache = fake.newCache()
        val attached = List(3) { call { cache.get(k) } }
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        attached.forEach { assertSame(e, it.error()) }
        assertEquals(1, fake.counts[k])

        val data = cache.get(k)

        assertEquals(2, fake.counts[k])
        assertEquals("ok#2", data.label)
    }

    // ---------------------------------------------------------------- Parallel keys

    // PAR-01
    @Test
    fun par01_differentKeys_runInParallel() = runTest {
        val fake = FakeProvider()
        val gates = mapOf(a to CompletableDeferred<Unit>(), b to CompletableDeferred())
        fake.behavior = { key, n ->
            gates.getValue(key).await()
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()

        val callA = call { cache.get(a) }
        val callB = call { cache.get(b) }
        runCurrent()

        assertEquals(1, fake.counts[a])
        assertEquals(1, fake.counts[b])
        assertFalse(callA.isDone)
        assertFalse(callB.isDone)

        gates.getValue(a).complete(Unit)
        gates.getValue(b).complete(Unit)
        runCurrent()

        assertEquals("a#1", callA.value().label)
        assertEquals("b#1", callB.value().label)
    }

    // PAR-02
    @Test
    fun par02_slowKey_doesNotBlockOtherKey() = runTest {
        val fake = FakeProvider()
        val gateA = CompletableDeferred<Unit>()
        fake.behavior = { key, n ->
            if(key == a) gateA.await()
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()

        val callA = call { cache.get(a) }
        runCurrent()
        val callB = call { cache.get(b) }
        runCurrent()

        assertEquals("b#1", callB.value().label)
        assertFalse(callA.isDone)

        gateA.complete(Unit)
        runCurrent()

        assertEquals("a#1", callA.value().label)
    }

    // PAR-03
    @Test
    fun par03_hit_notBlockedByPendingRequests() = runTest {
        val fake = FakeProvider()
        val gateA = CompletableDeferred<Unit>()
        fake.behavior = { key, n ->
            if(key == a) gateA.await()
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()
        val dataC = cache.get(c)

        val initiator = call { cache.get(a) }
        val waiter = call { cache.get(a) }
        runCurrent()
        assertFalse(initiator.isDone)
        assertFalse(waiter.isDone)

        // called directly: a hit must return without waiting for anything
        val hit = cache.get(c)

        assertSame(dataC, hit)
        assertEquals(1, fake.counts[c])
        assertFalse(initiator.isDone)
        assertFalse(waiter.isDone)

        gateA.complete(Unit)
        runCurrent()
        assertSame(initiator.value(), waiter.value())
    }

    // PAR-04
    @Test
    fun par04_failureOfOneKey_isolatedFromOthers() = runTest {
        val fake = FakeProvider()
        val gate = CompletableDeferred<Unit>()
        val ea = TestException("a failed")
        fake.behavior = { key, n ->
            gate.await()
            if(key == a) throw ea
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()

        val callsA = List(2) { call { cache.get(a) } }
        val callsB = List(2) { call { cache.get(b) } }
        runCurrent()
        assertEquals(1, fake.counts[a])
        assertEquals(1, fake.counts[b])

        gate.complete(Unit)
        runCurrent()

        callsA.forEach { assertSame(ea, it.error()) }
        val dataB = callsB.first().value()
        assertEquals("b#1", dataB.label)
        callsB.forEach { assertSame(dataB, it.value()) }
    }
}
