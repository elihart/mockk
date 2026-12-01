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
 * resolver mirrors that: if a class or interface between the proxy and [Method.getDeclaringClass]
 * declares a bridge with exactly the intercepted signature, the call is recorded against the
 * method that bridge stands for. This is the same rule the inline advice applies to bridges it intercepts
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

        // Search the proxy's supertypes nearest first, so the most specific override wins. The
        // proxy class itself is generated and declares no compiler bridges, so start above it.
        // Interfaces are searched as well as superclasses: with `-Xjvm-default=all` Kotlin puts
        // the bridge for a narrowed interface member in the sub-interface as a default method,
        // and a mocked interface has no superclass other than Object.
        val overridingTypes = supertypesNearestFirst(proxyClass).filter { it.overrides(method) }

        overridingTypes
            .firstNotNullOfOrNull { type ->
                type.declaredMethods
                    .firstOrNull { it.isBridgeWithSignatureOf(method) }
                    ?.let { BridgeMethodResolver.findBridgedMethod(it) }
            }?.let { return it }

        // Without `-Xjvm-default=all` Kotlin emits no bridge in a sub-interface that narrows a
        // member, so fall back to the override itself: a method of a subtype with the same name and
        // parameter types and a narrower return type. Return-type-only overloads (#1093) have
        // unrelated return types, so they never match.
        return overridingTypes.firstNotNullOfOrNull { type ->
            type.declaredMethods.firstOrNull { it.isCovariantOverrideOf(method) }
        }
    }

    /** Whether this type is a strict subtype of [method]'s declaring type, so it can override it. */
    private fun Class<*>.overrides(method: Method): Boolean = this != method.declaringClass && method.declaringClass.isAssignableFrom(this)

    private fun supertypesNearestFirst(proxyClass: Class<*>): List<Class<*>> {
        val result = LinkedHashSet<Class<*>>()
        val queue = ArrayDeque<Class<*>>()
        queue.addDirectSupertypesOf(proxyClass)
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            if (result.add(type)) {
                queue.addDirectSupertypesOf(type)
            }
        }
        return result.toList()
    }

    private fun Method.isCovariantOverrideOf(method: Method): Boolean =
        !isBridge &&
            !Modifier.isStatic(modifiers) &&
            name == method.name &&
            returnType != method.returnType &&
            method.returnType.isAssignableFrom(returnType) &&
            parameterTypes.contentEquals(method.parameterTypes)

    private fun ArrayDeque<Class<*>>.addDirectSupertypesOf(type: Class<*>) {
        type.superclass?.let { add(it) }
        addAll(type.interfaces)
    }

    private fun Method.isBridgeWithSignatureOf(method: Method): Boolean =
        isBridge &&
            !Modifier.isStatic(modifiers) &&
            name == method.name &&
            returnType == method.returnType &&
            parameterTypes.contentEquals(method.parameterTypes)
}
