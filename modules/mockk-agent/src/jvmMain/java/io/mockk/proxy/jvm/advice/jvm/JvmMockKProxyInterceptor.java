package io.mockk.proxy.jvm.advice.jvm;

import io.mockk.proxy.jvm.advice.BaseAdvice;
import io.mockk.proxy.jvm.advice.ProxyAdviceId;
import io.mockk.proxy.jvm.dispatcher.JvmMockKDispatcher;
import io.mockk.proxy.jvm.advice.OriginMethodResolver;
import io.mockk.proxy.jvm.advice.SubclassProxyBridgeResolver;
import io.mockk.proxy.jvm.util.DefaultInterfaceMethodResolver;
import net.bytebuddy.implementation.bind.annotation.*;

import java.lang.reflect.Method;
import java.util.concurrent.Callable;

public class JvmMockKProxyInterceptor extends BaseAdvice {
    public JvmMockKProxyInterceptor(MockHandlerMap handlers) {
        super(handlers);
    }

    @RuntimeType
    @BindingPriority(BindingPriority.DEFAULT * 2)
    public static Object intercept(@ProxyAdviceId long id,
                                   @This Object self,
                                   @Origin Method method,
                                   @Origin String origin,
                                   @AllArguments Object[] args,
                                   @SuperCall final Callable<Object> originalMethod) throws Throwable {
        JvmMockKDispatcher dispatcher = get(id, self);

        if (dispatcher == null) {
            return originalMethod.call();
        }

        Method trueMethod = resolve(self, method, origin, args);
        return dispatcher.handle(self, trueMethod, args, originalMethod);
    }

    @RuntimeType
    public static Object interceptNoSuper(@ProxyAdviceId long id,
                                          @This Object self,
                                          @Origin Method method,
                                          @Origin String origin,
                                          @AllArguments Object[] args) throws Throwable {
        JvmMockKDispatcher dispatcher = get(id, self);

        if (dispatcher == null) {
            return null;
        }

        Method trueMethod = resolve(self, method, origin, args);
        return dispatcher.handle(self, trueMethod, args, DefaultInterfaceMethodResolver.Companion.getDefaultImplementationOrNull$mockk_agent(self, trueMethod, args));

    }

    /**
     * The method a proxy call is recorded against: the overload Byte Buddy's {@code @Origin}
     * constant may have cross-wired is corrected first, then a supertype signature that the mocked
     * class implements through a bridge is mapped to the method the bridge forwards to.
     */
    private static Method resolve(Object self, Method method, String origin, Object[] args) {
        Method trueMethod = OriginMethodResolver.INSTANCE.resolve(method, origin);
        return SubclassProxyBridgeResolver.INSTANCE.resolve(self, trueMethod, args);
    }
}
