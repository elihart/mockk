package io.mockk.proxy.jvm.advice

import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Records a call that reaches a subclass proxy through a supertype signature against the method
 * the mocked class actually implements it with.
 *
 * When a class overrides a member with a more specific type, the compiler emits a bridge with the
 * supertype's signature that forwards to the overriding method:
 *
 * ```
 * open class Request { open fun withListener(l: Listener): Request }
 * abstract class RequestV2 : Request() { override fun withListener(l: Listener): RequestV2 }
 * // RequestV2 also gets the bridge `withListener(Listener): Request`
 * ```
 *
 * Subclass proxies key their method graph by return type as well (see `SubclassInstrumentation`),
 * so the bridge's signature is a graph node of its own and the generated `$Subclass` overrides
 * it separately. A call through a `Request` reference then reaches the advice with
 * `Request.withListener` as its `@Origin`, while `every { mock.withListener(...) }` was recorded
 * against `RequestV2.withListener`. The two never match, so the stub is silently skipped and a
 * relaxed mock returns its default answer.
 *
 * A real (unmocked) instance would run the bridge, which calls the overriding method. This
 * resolver mirrors that: if a class between the proxy and [Method.getDeclaringClass] declares a
 * bridge with exactly the intercepted signature, the call is recorded against the method that
 * bridge stands for. This is the same rule the inline advice applies to bridges it intercepts
 * (see [BaseAdvice]), applied on the subclass-proxy path.
 *
 * Return-type-only overloads (#1093) are unaffected: they are distinct methods, not bridges, so
 * no bridge matches their signature.
 *
 * Public only because the Java-written advice classes in `io.mockk.proxy.jvm.advice.jvm` call
 * into it; it is not part of MockK's agent API.
 */
object SubclassProxyBridgeResolver {
    /**
     * Per proxy class, the method each intercepted method is recorded against. A method maps to
     * itself when no bridge applies. [ClassValue] keeps the cache from pinning proxy classes, and
     * through them their class loaders, after the mock is gone.
     */
    private val overridesByProxyClass =
        object : ClassValue<ConcurrentHashMap<Method, Method>>() {
            override fun computeValue(type: Class<*>) = ConcurrentHashMap<Method, Method>()
        }

    /**
     * @return the method a call to [method] on [self] should be recorded against: the method a
     * bridge in [self]'s class hierarchy forwards [method] to, or [method] itself when there is no
     * such bridge or [arguments] do not fit the bridged method's parameters.
     */
    fun resolve(
        self: Any,
        method: Method,
        arguments: Array<Any?>,
    ): Method {
        val resolved =
            overridesByProxyClass
                .get(self.javaClass)
                .computeIfAbsent(method) { findBridgedOverride(self.javaClass, it) ?: it }

        return if (resolved === method || BridgeMethodResolver.acceptsArguments(resolved, arguments)) {
            resolved
        } else {
            method
        }
    }

    private fun findBridgedOverride(
        proxyClass: Class<*>,
        method: Method,
    ): Method? {
        if (Modifier.isStatic(method.modifiers)) {
            return null
        }
        if (method.isBridge) {
            return BridgeMethodResolver.findBridgedMethod(method)
        }

        // The proxy class itself is generated and declares no compiler bridges; start above it.
        var clazz: Class<*>? = proxyClass.superclass
        while (clazz != null && clazz != method.declaringClass) {
            val bridge = clazz.declaredMethods.firstOrNull { it.isBridgeWithSignatureOf(method) }
            if (bridge != null) {
                return BridgeMethodResolver.findBridgedMethod(bridge)
            }
            clazz = clazz.superclass
        }
        return null
    }

    private fun Method.isBridgeWithSignatureOf(method: Method): Boolean =
        isBridge &&
            !Modifier.isStatic(modifiers) &&
            name == method.name &&
            returnType == method.returnType &&
            parameterTypes.contentEquals(method.parameterTypes)
}
