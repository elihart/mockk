package io.mockk.it

import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Recording a call that returns [Thread] makes MockK build a temporary mock for the result, which
 * instruments `java.lang.Thread` itself. On recent JDKs (25 here) `ThreadLocal.get` reads the
 * thread's map through the `Thread.threadLocals()` method, so once `Thread` is instrumented every
 * `ThreadLocal` read runs MockK's advice. The advice must not read a `ThreadLocal` before it knows the
 * receiver is a mock, or every thread in the JVM recurses until the stack overflows.
 *
 * Only a JDK whose `ThreadLocal` goes through `Thread.threadLocals()` can catch a regression here;
 * on older JDKs these tests pass either way.
 */
class ThreadReturnTypeTest {
    class ThreadHolder {
        fun thread(): Thread = Thread.currentThread()
    }

    @Test
    fun stubbedThreadReturningCallAnswersWithoutRecursion() {
        val thread = Thread("stubbed")
        val holder = mockk<ThreadHolder> { every { thread() } returns thread }

        assertSame(thread, holder.thread())
    }

    @Test
    fun threadLocalsStillWorkAfterThreadIsInstrumented() {
        mockk<ThreadHolder> { every { thread() } returns Thread("stubbed") }
        val local = ThreadLocal.withInitial { "value" }

        assertEquals("value", local.get())
    }
}
