@file:OptIn(ExperimentalCoroutinesApi::class)

package com.tsarsprocket.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Tests of `SprocketsCache.get` cancellation behaviour (SPEC 2.4.5). */
class SprocketsCacheCancellationTest {

    private val k = TestKey("k")

    /**
     * Provider behaviour in which every invocation waits on its own gate (see [gates]) and records
     * whether it was cancelled while waiting. Data is labelled `"<key id>#<invocation>"`.
     */
    private class GatedInvocations(private val fake: FakeProvider) {
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var cancelledInvocations = 0

        init {
            fake.behavior = { key, n ->
                val gate = CompletableDeferred<Unit>()
                gates += gate
                try {
                    gate.await()
                } catch(e: CancellationException) {
                    cancelledInvocations++
                    throw e
                }
                Payload("${key.id}#$n")
            }
        }
    }

    // CAN-01
    @Test
    fun can01_cancelWaiter_requestUnaffected() = runTest {
        val fake = FakeProvider()
        val invocations = GatedInvocations(fake)
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        val waiter1 = call { cache.get(k) }
        val waiter2 = call { cache.get(k) }
        runCurrent()
        assertEquals(1, fake.counts[k])

        waiter1.cancel()
        runCurrent()
        assertIs<CancellationException>(waiter1.error())
        assertFalse(initiator.isDone)
        assertFalse(waiter2.isDone)

        invocations.gates.single().complete(Unit)
        runCurrent()

        val data = initiator.value()
        assertSame(data, waiter2.value())
        assertEquals(1, fake.counts[k])
        assertEquals(0, invocations.cancelledInvocations)
    }

    // CAN-02
    @Test
    fun can02_cancelInitiator_waitersTakeOver() = runTest {
        val fake = FakeProvider()
        val invocations = GatedInvocations(fake)
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        val waiter1 = call { cache.get(k) }
        val waiter2 = call { cache.get(k) }
        runCurrent()
        assertEquals(1, fake.counts[k])

        initiator.cancel()
        runCurrent()

        assertIs<CancellationException>(initiator.error())
        assertEquals(1, invocations.cancelledInvocations)
        // waiters are not failed; exactly one of them became the new initiator, the other attached to it
        assertFalse(waiter1.isDone)
        assertFalse(waiter2.isDone)
        assertEquals(2, fake.counts[k])
        assertEquals(2, invocations.gates.size)

        invocations.gates[1].complete(Unit)
        runCurrent()

        val data = waiter1.value()
        assertEquals("k#2", data.label)
        assertSame(data, waiter2.value())
        assertEquals(2, fake.counts[k])
        // data of the second invocation is stored
        assertSame(data, cache.get(k))
        assertEquals(2, fake.counts[k])
    }

    // CAN-03
    @Test
    fun can03_cancelInitiator_noWaiters_nothingStored() = runTest {
        val fake = FakeProvider()
        val invocations = GatedInvocations(fake)
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        assertEquals(1, fake.counts[k])

        initiator.cancel()
        runCurrent()

        assertIs<CancellationException>(initiator.error())
        assertEquals(1, invocations.cancelledInvocations, "provider coroutine must have been cancelled")

        val next = call { cache.get(k) }
        runCurrent()
        assertEquals(2, fake.counts[k])
        invocations.gates[1].complete(Unit)
        runCurrent()
        assertEquals("k#2", next.value().label)
    }

    // CAN-04
    @Test
    fun can04_cancelEveryone_noStuckRequest() = runTest {
        val fake = FakeProvider()
        val invocations = GatedInvocations(fake)
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        val waiters = List(2) { call { cache.get(k) } }
        runCurrent()

        initiator.cancel()
        waiters.forEach { it.cancel() }
        runCurrent()

        assertIs<CancellationException>(initiator.error())
        waiters.forEach { assertIs<CancellationException>(it.error()) }
        assertEquals(1, fake.counts[k])

        val fresh = call { cache.get(k) }
        runCurrent()
        assertEquals(2, fake.counts[k])
        invocations.gates.last().complete(Unit)
        runCurrent()
        assertEquals("k#2", fresh.value().label)
    }

    // CAN-05
    @Test
    fun can05_abandonedResult_notStored() = runTest {
        val fake = FakeProvider()
        val invocations = GatedInvocations(fake)
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        val waiter = call { cache.get(k) }
        runCurrent()

        initiator.cancel()
        runCurrent()
        assertEquals(2, fake.counts[k])
        invocations.gates[1].complete(Unit)
        runCurrent()

        val data = waiter.value()
        assertEquals("k#2", data.label)
        assertSame(data, cache.get(k))
        assertEquals(2, fake.counts[k])
    }

    // CAN-06
    @Test
    fun can06_providerException_whenInitiatorCancelled_isAbandonment() = runTest {
        val fake = FakeProvider()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val x = TestException("thrown by the provider while its caller is cancelled")
        fake.behavior = { key, n ->
            val gate = CompletableDeferred<Unit>()
            gates += gate
            try {
                gate.await()
            } catch(e: CancellationException) {
                throw x
            }
            Payload("${key.id}#$n")
        }
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        val waiter = call { cache.get(k) }
        runCurrent()

        initiator.cancel()
        runCurrent()

        // the initiator's call ends with the exception that ended the provider
        assertSame(x, initiator.error())
        // the waiter is not failed with x: it took over with a new provider invocation
        assertFalse(waiter.isDone)
        assertEquals(2, fake.counts[k])

        gates[1].complete(Unit)
        runCurrent()

        val data = waiter.value()
        assertEquals("k#2", data.label)
        assertSame(data, cache.get(k))
        assertEquals(2, fake.counts[k])
    }

    // CAN-07
    @Test
    fun can07_providerReturnsAfterCancel_dataPublished() = runTest {
        val fake = FakeProvider()
        val data = Payload("d")
        var pending: Continuation<Payload>? = null
        // a plain (non-cancellable) suspension: the provider ignores cancellation of its caller
        fake.behavior = { _, _ -> suspendCoroutine { pending = it } }
        val cache = fake.newCache()
        val initiator = call { cache.get(k) }
        runCurrent()
        val waiter = call { cache.get(k) }
        runCurrent()
        assertEquals(1, fake.counts[k])

        initiator.cancel()
        runCurrent()
        assertFalse(waiter.isDone)
        assertEquals(1, fake.counts[k])

        pending!!.resume(data)
        runCurrent()

        assertSame(data, waiter.value())
        assertEquals(1, fake.counts[k])
        assertSame(data, cache.get(k))
        assertEquals(1, fake.counts[k])
        // the initiator's own call must have ended (not hang); only cancellation is acceptable as a failure
        assertTrue(initiator.isDone)
        initiator.result!!.exceptionOrNull()?.let { assertIs<CancellationException>(it) }
    }
}
