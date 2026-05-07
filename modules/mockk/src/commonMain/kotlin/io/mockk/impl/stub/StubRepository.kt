package io.mockk.impl.stub

import io.mockk.MockKException
import io.mockk.impl.InternalPlatform
import io.mockk.impl.MultiNotifier.Session
import io.mockk.impl.WeakRef
import io.mockk.impl.log.SafeToString

class StubRepository(
    val safeToString: SafeToString,
) {
    private val stubs = InternalPlatform.weakMap<Any, WeakRef>()
    private val recordCallMultiNotifier = InternalPlatform.multiNotifier()

    fun stubFor(mock: Any): Stub =
        get(mock)
            ?: throw MockKException(safeToString.exec { "can't find stub $mock" })

    fun add(
        mock: Any,
        stub: Stub,
    ) {
        stubs[mock] = InternalPlatform.weakRef(stub)
    }

    fun remove(mock: Any) = stubs.remove(mock)?.value as? Stub

    operator fun get(mock: Any): Stub? = stubs[mock]?.value as? Stub

    // Returned as Iterable — not List — so iteration dereferences each WeakRef on demand and
    // no fresh ArrayList is allocated per call. allStubs is read on every
    // MockKGateway.clearAllMocks and every verification, so the per-call allocation showed up
    // in allocation profiles on large test suites. All production callers iterate forEach-
    // style, so the weaker return type is a drop-in replacement.
    val allStubs: Iterable<Stub>
        get() =
            Iterable {
                stubs.values
                    .asSequence()
                    .mapNotNull { it.value as? Stub }
                    .iterator()
            }

    internal fun clear() = stubs.clear()

    fun notifyCallRecorded(stub: MockKStub) {
        recordCallMultiNotifier.notify(stub)
    }

    fun openRecordCallAwaitSession(
        stubs: List<Stub>,
        timeout: Long,
    ): Session = recordCallMultiNotifier.openSession(stubs, timeout)
}
