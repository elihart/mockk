package io.mockk.impl.instantiation

import io.mockk.InternalPlatformDsl.toStr
import io.mockk.MockKException
import io.mockk.MockKGateway
import io.mockk.MockKGateway.StaticMockFactory
import io.mockk.impl.InternalPlatform.hkd
import io.mockk.impl.log.Logger
import io.mockk.impl.stub.ClearKind
import io.mockk.impl.stub.MockType
import io.mockk.impl.stub.SpyKStub
import io.mockk.impl.stub.StubGatewayAccess
import io.mockk.impl.stub.StubRepository
import io.mockk.impl.stub.clearKind
import io.mockk.proxy.MockKAgentException
import io.mockk.proxy.MockKStaticProxyMaker
import kotlin.reflect.KClass

class JvmStaticMockFactory(
    val proxyMaker: MockKStaticProxyMaker,
    val stubRepository: StubRepository,
    val gatewayAccess: StubGatewayAccess,
) : StaticMockFactory {
    val refCntMap = RefCounterMap<KClass<*>>()

    override fun staticMockk(cls: KClass<*>): () -> Unit {
        // Always re-register the stub + handler, regardless of refCnt state.
        //
        // Why this is unconditional:
        //   The agent factory's `staticHandlers` map is JVM-wide (singleton). When a different
        //   gateway, classloader, or Robolectric Sandbox calls `mockkStatic(X::class)` after a
        //   prior caller already incremented refCnt[X], the install body must still run so
        //   that `staticHandlers[X]` reflects the current caller's stub + recorder. Otherwise
        //   the map keeps pointing at the prior caller's handler and `every { ... }` routes
        //   into the wrong gateway's CallRecorder, producing "Missing mocked calls".
        //
        // Cost of always running the body:
        //   `proxyMaker.staticProxy(...)` reaches `ClassTransformationSpecMap.applyTransformation`
        //   which sees `sameTransforms == true` (staticIntercept N -> N+1, no boolean flip)
        //   and skips the actual `retransformClasses` STW pause. Net work is registry-only:
        //   build a SpyKStub, write `staticHandlers[cls.java] = handler`, register a fresh
        //   cancellation lambda. The only state that grows unbounded is the spec map's
        //   staticIntercept count, which is harmless for test JVMs (the JVM exits between
        //   suites).
        //
        // refCnt bookkeeping: still incremented per call so the matching `unmockkStatic(X)`
        // (which decrements) stays balanced for callers that use it.
        refCntMap.incrementRefCnt(cls)
        log.debug { "Creating/refreshing static mockk for ${cls.toStr()}" }

        val stub =
            SpyKStub(
                cls,
                "static " + cls.simpleName,
                gatewayAccess,
                true,
                MockType.STATIC,
            )

        log.trace { "Building static proxy for ${cls.toStr()} hashcode=${hkd(cls)}" }
        val cancellation =
            try {
                proxyMaker.staticProxy(cls.java, JvmMockFactoryHelper.mockHandler(stub))
            } catch (ex: MockKAgentException) {
                throw MockKException("Failed to build static proxy", ex)
            }

        stub.hashCodeStr = hkd(cls.java)
        stub.disposeRoutine = cancellation::cancel

        stubRepository.add(cls.java, stub)

        return {
            if (refCntMap.decrementRefCnt(cls)) {
                val stub = stubRepository[cls.java]
                stub?.let {
                    log.debug { "Disposing static mockk for $cls" }
                    it.dispose()
                }
            }
        }
    }

    override fun clear(
        type: KClass<*>,
        options: MockKGateway.ClearOptions,
    ) {
        stubRepository[type.java]?.clear(options)
    }

    override fun clearAll(
        options: MockKGateway.ClearOptions,
        currentThreadOnly: Boolean,
    ) {
        val currentThreadId = Thread.currentThread().id
        stubRepository.allStubs.forEach { stub ->
            if (currentThreadOnly && currentThreadId != stub.threadId) {
                return@forEach
            }
            if (stub.clearKind == ClearKind.STATIC) {
                stub.clear(options)
            }
        }
    }

    companion object {
        val log = Logger<JvmStaticMockFactory>()
    }
}
