package io.mockk.proxy.jvm.advice

import io.mockk.proxy.MockKInvocationHandler
import io.mockk.proxy.jvm.advice.jvm.MockHandlerMap
import io.mockk.proxy.jvm.dispatcher.JvmMockKDispatcher
import java.lang.reflect.Method
import java.util.Random
import java.util.concurrent.Callable
import kotlin.coroutines.Continuation

internal open class BaseAdvice(
    private val handlers: MockHandlerMap,
) : JvmMockKDispatcher() {
    val id = randomGen.nextLong()

    override fun handler(
        self: Any,
        method: Method,
        arguments: Array<Any?>,
    ): Callable<*>? {
        val handler =
            handlers[self]
                ?: constructingHandlerFor(self, method)?.takeIf {
                    // Calls the JDK makes to itself while a construction window is open run
                    // the original implementation, like for active static mocks (#1402): the
                    // receivers of those calls are arbitrary instances, not the proxy under
                    // construction (#1288).
                    !JdkInternalCallGuard.isJdkInternalCall(self.javaClass, method)
                }
                ?: return null

        if (SelfCallEliminator.isSelf(self, method)) {
            return null
        }

        if (!method.isBridge) {
            return Interceptor(handler, self, method, arguments)
        }

        // Suspend bridges forward the continuation and adapt the result for their caller.
        if (method.parameterTypes.lastOrNull() == Continuation::class.java) {
            return null
        }

        val bridgedMethod =
            BridgeMethodResolver.findBridgedMethod(method, arguments)
                ?: return null

        return Interceptor(handler, self, bridgedMethod, arguments, originalMethod = method)
    }

    override fun constructorDone(
        self: Any,
        arguments: Array<Any?>,
    ) {
        val handler =
            handlers[self::class.java]
                ?: return

        handler.invocation(self, null, null, arguments)
    }

    override fun handle(
        self: Any,
        method: Method,
        arguments: Array<Any?>,
        originalMethod: Callable<Any>?,
    ): Any? {
        val handler =
            handler(self, method, arguments)
                ?: originalMethod

        return handler?.call()
    }

    override fun isMock(instance: Any): Boolean {
        // in order to avoid endless checks when concurrent hashmap is mocked we need to exclude handlers map explicitly
        return handlers.isMock(instance) || constructingMatches(instance)
    }

    companion object {
        private val randomGen = Random()

        /**
         * State of a proxy that is currently being instantiated through its real default
         * constructor on [thread] (#1288). The state is owned by [BaseAdvice] itself.
         *
         * It cannot live in a separate object: [isMock] is reachable from the mockk-advised
         * `java.lang.Object.equals`, because mocking any class instruments its whole superclass
         * chain up to `Object`. Coverage agents probe every class initialization, and their probe
         * compares arrays through `Object.equals`, so the first call hitting a not-yet-initialized
         * class referenced from [isMock] re-enters that class's own half-done initialization and
         * poisons it (`ExceptionInInitializerError`, then `NoClassDefFoundError` for the rest of
         * the JVM). `BaseAdvice` is initialized when the agent creates its advice instances,
         * before any code instrumented by those instances can run, so its state is always
         * already initialized on this path.
         */
        private class ConstructingState(
            val thread: Thread,
            val cls: Class<*>,
            val handler: MockKInvocationHandler,
        )

        /**
         * The construction windows open right now on any thread, oldest first.
         *
         * This is deliberately not a `ThreadLocal`. [isMock] and [constructingHandlerFor] run in the
         * advice of every instrumented method, including `Object.equals` and, once a test makes
         * MockK instrument `java.lang.Thread` (recording a call that returns `Thread` builds a
         * temporary `Thread` mock), the methods of `Thread` itself. On recent JDKs
         * `ThreadLocal.get` reads the map through the instance method `Thread.threadLocals()`, so a
         * `ThreadLocal` read here re-entered this advice from that method and recursed until the
         * stack overflowed, on every thread in the JVM.
         *
         * An array matched by identity against [Thread.currentThread] (a native method, so never
         * advised) calls nothing that can be instrumented. Windows are short and rare, so the array
         * is almost always empty and the lookup is a single volatile read.
         */
        @Volatile
        private var constructingStates: Array<ConstructingState> = emptyArray()

        private val constructingStatesLock = Any()

        fun <T : Any> duringConstructing(
            cls: Class<*>,
            handler: MockKInvocationHandler,
            block: () -> T,
        ): T {
            if (cls === Object::class.java) {
                return block()
            }

            val state = ConstructingState(Thread.currentThread(), cls, handler)
            synchronized(constructingStatesLock) {
                constructingStates = constructingStates + state
            }
            return try {
                block()
            } finally {
                synchronized(constructingStatesLock) {
                    constructingStates = constructingStates.withoutLast(state)
                }
            }
        }

        /** The newest construction window open on the current thread, if any. */
        private fun currentConstructingState(): ConstructingState? {
            val states = constructingStates
            if (states.isEmpty()) {
                return null
            }
            val thread = Thread.currentThread()
            var i = states.size - 1
            while (i >= 0) {
                val state = states[i]
                if (state.thread === thread) {
                    return state
                }
                i--
            }
            return null
        }

        /** This array without [state], found by identity so no advised `equals` runs. */
        private fun Array<ConstructingState>.withoutLast(state: ConstructingState): Array<ConstructingState> {
            var index = size - 1
            while (index >= 0 && this[index] !== state) {
                index--
            }
            if (index < 0) {
                return this
            }
            return copyOfRange(0, index) + copyOfRange(index + 1, size)
        }

        fun constructingMatches(self: Any?): Boolean {
            val state = currentConstructingState() ?: return false
            return self != null && state.cls.isInstance(self)
        }

        fun constructingHandlerFor(
            self: Any?,
            method: Method?,
        ): MockKInvocationHandler? {
            val state = currentConstructingState() ?: return null
            if (self == null || !state.cls.isInstance(self)) {
                return null
            }
            if (method == null || method.declaringClass === Object::class.java) {
                return null
            }
            return state.handler
        }
    }
}
