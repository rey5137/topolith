package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.Advisor;
import org.springframework.aop.SpringProxy;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.NativeDetector;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.PriorityOrdered;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;

/**
 * The advice on an internal module's provider beans: the D-2 transaction boundary (R-EXT-07, D-47) and the call
 * observation of an internal module (R-EXT-11, D-86), on one proxy with the observation in front.
 * Every call through a provided contract interface runs with {@code NOT_SUPPORTED}, so a caller's transaction is
 * suspended and the callee's own {@code @Transactional} decides; the advice sits outside Spring's transaction
 * interceptor, for every caller, the module's own code included. The boundary does nothing without a
 * {@link PlatformTransactionManager}, the observation nothing without an observer, and an external or {@code none}
 * module's beans never get either (INV-2). A final handler provider fails with TL0029 whichever advice would apply
 * (D-89); a loopback module's provider takes the boundary only, its call being observed on the client. A bean of a
 * contract the module declaration lists (D-110) is the module's by its definition, so it is advised whatever its
 * class: a JDK proxy, or a factory result from outside the module's package.
 */
final class ContractTransactionBoundary implements BeanPostProcessor, PriorityOrdered {
    /** The counter of calls that found a caller transaction (tagged {@code module} and {@code contract}). */
    static final String METRIC = "topolith.contract.calls.in.transaction";

    /** Holds the definition so this class loads without spring-tx. */
    private static final class Suspension {
        static final TransactionDefinition NOT_SUPPORTED = new DefaultTransactionDefinition(
                TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    /** Counts a contract call made inside a caller transaction. */
    interface CallCounter {
        void count(String module, String contract);
    }

    private static final boolean WEB = ClassUtils.isPresent(
            "org.springframework.web.context.request.RequestContextHolder",
            ContractTransactionBoundary.class.getClassLoader());

    private final BeanFactory beanFactory;
    private final CallCounter counter;
    private final boolean transactionApi;
    private final BooleanSupplier nativeImage;
    private volatile Boolean transactional;
    private volatile Optional<CallObserver> observer;

    ContractTransactionBoundary(BeanFactory beanFactory) {
        this(beanFactory, NativeDetector::inNativeImage);
    }

    /** {@code nativeImage} is a seam: the native-only TL0067 branch cannot run in a JVM test. */
    ContractTransactionBoundary(BeanFactory beanFactory, BooleanSupplier nativeImage) {
        this.beanFactory = beanFactory;
        this.nativeImage = nativeImage;
        ClassLoader classLoader = beanFactory instanceof ConfigurableBeanFactory configurable
                ? configurable.getBeanClassLoader() : null;
        this.counter = ClassUtils.isPresent("io.micrometer.core.instrument.MeterRegistry", classLoader)
                ? new MicrometerCallCounter(beanFactory) : (module, contract) -> { };
        this.transactionApi = ClassUtils.isPresent("org.springframework.transaction.PlatformTransactionManager",
                classLoader);
    }

    /** After Spring's auto-proxy creator, so the advice can go in front of the transaction interceptor. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    Class<?> determineBeanType(Class<?> beanClass, String beanName) {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)
                || !configurable.containsSingleton(TopologyResolver.RESOLUTION_BEAN)) {
            return beanClass;
        }
        // An interface-returning factory does not reveal the concrete class or its final/handler status at AOT.
        if (beanClass.isInterface()) {
            return beanClass;
        }
        boolean cglib = SpringProxy.class.isAssignableFrom(beanClass)
                && beanClass.getName().contains(ClassUtils.CGLIB_CLASS_SEPARATOR);
        boolean aop = SpringProxy.class.isAssignableFrom(beanClass) && (Proxy.isProxyClass(beanClass) || cglib);
        Class<?> type = ClassUtils.getUserClass(beanClass);
        boolean last = Modifier.isFinal(type.getModifiers()) && !aop;
        List<Advisor> advisors = advisors(type, beanName, last);
        if (advisors.isEmpty()) {
            return beanClass;
        }
        boolean classBased = cglib || (!aop && !last && !beanClass.isInterface());
        // An existing Advised may be frozen at runtime. Generate its outer proxy as well as the reusable type.
        return proxyFactory(beanClass, classBased, advisors).getProxyClass(beanClass.getClassLoader());
    }

    private List<Advisor> advisors(Class<?> type, String beanName, boolean last) {
        TopologyResolver.Resolution resolution = beanFactory.getBean(TopologyResolver.RESOLUTION_BEAN,
                TopologyResolver.Resolution.class);
        String definition = definitionOwner(beanName, resolution);
        String module = definition != null
                && !contracts(resolution.listed().getOrDefault(definition, Set.of()), type, beanName).isEmpty()
                ? definition : ModuleHandlers.internalOwner(resolution.topology(), type);
        Set<String> names = module == null ? Set.of() : resolution.contracts().getOrDefault(module, Set.of());
        if (module == null) {
            if (resolution.listed().values().stream().allMatch(Set::isEmpty)) {
                return List.of();
            }
            module = definitionOwner(beanName, resolution);
            names = module == null ? Set.of() : resolution.listed().getOrDefault(module, Set.of());
            if (names.isEmpty()) {
                return List.of();
            }
        }
        List<Class<?>> contracts = contracts(names, type, beanName);
        boolean observed = resolution.topology().mode(module) == Mode.INTERNAL;
        boolean transactional = hasTransactionManager();
        if (contracts.isEmpty() || !(observed || transactional)) {
            return List.of();
        }
        if (last && handler(type)) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0029, "provider bean '" + beanName
                    + "' of module '" + module + "' is a final handler ("
                    + type.getName() + ") and cannot take the contract call advice (the call observation and the "
                    + "transaction boundary): an interface-only proxy would hide its routes and its class.",
                    "Make " + type.getSimpleName() + " non-final, as Spring's @Transactional requires."));
        }
        Provided provided = new Provided(contracts);
        List<Advisor> advisors = new ArrayList<>();
        if (observed) {
            advisors.add(new DefaultPointcutAdvisor(new Observed(module, provided)));
        }
        if (transactional) {
            advisors.add(new DefaultPointcutAdvisor(new Boundary(module, provided)));
        }
        return advisors;
    }

    private static ProxyFactory proxyFactory(Class<?> type, boolean classBased, List<Advisor> advisors) {
        ProxyFactory factory = new ProxyFactory();
        factory.setTargetClass(type);
        factory.setInterfaces(ClassUtils.getAllInterfacesForClass(type));
        factory.setProxyTargetClass(classBased);
        advisors.forEach(factory::addAdvisor);
        return factory;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        Class<?> type = AopProxyUtils.ultimateTargetClass(bean);
        boolean last = Modifier.isFinal(type.getModifiers()) && !AopUtils.isAopProxy(bean);
        List<Advisor> advisors = advisors(type, beanName, last);
        if (advisors.isEmpty()) {
            return bean;
        }
        if (bean instanceof Advised advised && !advised.isFrozen()) {
            for (int i = advisors.size() - 1; i >= 0; i--) {
                advised.addAdvisor(0, advisors.get(i));
            }
            return bean;
        }
        // a final non-handler (a lambda, a JDK proxy class) gets the interface proxy; a frozen CGLIB proxy stays
        // class-based
        boolean classBased = AopUtils.isCglibProxy(bean) || (!AopUtils.isAopProxy(bean) && !last);
        if (classBased && nativeImage.getAsBoolean() && interfaceFactory(beanName)) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0067, "provider bean '" + beanName
                    + "' of type " + type.getName() + " comes from a factory declared to return an interface, so "
                    + "AOT could not pre-generate the class proxy that carries its contract call advice (D-187).",
                    "Declare the factory's return type as " + type.getSimpleName() + ", then rebuild the image."));
        }
        ProxyFactory factory = proxyFactory(bean.getClass(), classBased, advisors);
        factory.setTarget(bean);
        return factory.getProxy(type.getClassLoader());
    }

    /** The managers in bean-name order, looked up on each call so one created after startup is included. */
    private List<PlatformTransactionManager> managers() {
        return List.copyOf(new TreeMap<>(((ListableBeanFactory) beanFactory)
                .getBeansOfType(PlatformTransactionManager.class)).values());
    }

    /** Looked up once, by definition, so no transaction manager is created early. */
    private boolean hasTransactionManager() {
        Boolean known = transactional;
        if (known == null) {
            known = transactionApi && beanFactory instanceof ListableBeanFactory listable
                    && listable.getBeanNamesForType(PlatformTransactionManager.class, false, false).length > 0;
            transactional = known;
        }
        return known;
    }

    /** Whether {@code type} is a web handler, whose routes and class an interface-only proxy would hide. */
    private static boolean handler(Class<?> type) {
        return AnnotatedElementUtils.hasAnnotation(type, Controller.class)
                || AnnotatedElementUtils.isAnnotated(type, "org.springframework.web.bind.annotation.RequestMapping");
    }

    /** The internal module that contributed the bean's definition (D-61), or null; only a listed contract needs it. */
    private String definitionOwner(String beanName, TopologyResolver.Resolution resolution) {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory factory)
                || !factory.containsBeanDefinition(beanName)) {
            return null;
        }
        String owner = ModuleBeans.owner(factory.getBeanDefinition(beanName), resolution).orElse(null);
        return owner != null && resolution.topology().internal().contains(owner) ? owner : null;
    }

    /** Whether the bean factory's class loader loads {@code name}. */
    private boolean loadsThroughFactory(String name) {
        ClassLoader loader = beanFactory instanceof ConfigurableBeanFactory factory
                ? factory.getBeanClassLoader() : null;
        try {
            Class.forName(name, false, loader != null ? loader : getClass().getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * The contracts of {@code names} that {@code type} implements. On a JVM a name that does not load is skipped; on
     * an AOT host every name loaded at build time, so one that no longer loads is drift (TL0063).
     */
    private List<Class<?>> contracts(Set<String> names, Class<?> type, String beanName) {
        List<Class<?>> contracts = new ArrayList<>();
        for (String name : names) {
            try {
                Class<?> contract = Class.forName(name, false, type.getClassLoader());
                if (contract.isInterface() && contract.isAssignableFrom(type)) {
                    contracts.add(contract);
                }
            } catch (ClassNotFoundException | LinkageError e) {
                // TL0026 reports an external module's unloadable contract; on a JVM there is nothing to advise
                // a type whose loader cannot see the name (bootstrap, platform) cannot implement it: not drift
                if (aot() && !loadsThroughFactory(name)) {
                    TopolithException failure = new TopolithException(new Diagnostic(TopolithCode.TL0063,
                            "AOT topology drift for bean '" + beanName + "': contract " + name
                                    + " loaded at build time but not at runtime (" + e + ").",
                            "Restore the module's API JAR, or rebuild the AOT host."));
                    failure.initCause(e);
                    throw failure;
                }
            }
        }
        return contracts;
    }

    /** Whether the bean's definition declares an interface type, as an interface-returning factory does. */
    private boolean interfaceFactory(String beanName) {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory factory)
                || !factory.containsBeanDefinition(beanName)) {
            return false;
        }
        Class<?> declared = factory.getMergedBeanDefinition(beanName).getResolvableType().resolve();
        return declared != null && declared.isInterface();
    }

    /** Whether this context runs from generated AOT code, where the contract names were loaded at build time. */
    private boolean aot() {
        return beanFactory instanceof ConfigurableListableBeanFactory factory
                && factory.containsSingleton(RecordedTopology.BEAN_NAME);
    }

    /** The contracts a provider bean implements, and which of them declares a called method. */
    private static final class Provided {
        private final List<Class<?>> contracts;
        private final Map<Method, Optional<Class<?>>> declaring = new ConcurrentHashMap<>();

        Provided(List<Class<?>> contracts) {
            this.contracts = contracts;
        }

        /** The contract declaring {@code method}, or null when the method is not part of one. */
        Class<?> contractOf(Method method) {
            return declaring.computeIfAbsent(method, this::declaringContract).orElse(null);
        }

        private Optional<Class<?>> declaringContract(Method method) {
            for (Class<?> contract : contracts) {
                try {
                    contract.getMethod(method.getName(), method.getParameterTypes());
                    return Optional.of(contract);
                } catch (NoSuchMethodException e) {
                    // not this contract's method
                }
            }
            return Optional.empty();
        }
    }

    private final class Boundary implements MethodInterceptor {
        private final String module;
        private final Provided provided;

        Boundary(String module, Provided provided) {
            this.module = module;
            this.provided = provided;
        }

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            Class<?> contract = provided.contractOf(invocation.getMethod());
            if (contract == null || !TransactionSynchronizationManager.isActualTransactionActive()) {
                return invocation.proceed();
            }
            counter.count(module, contract.getName());
            return suspended(managers(), invocation);
        }
    }

    /** The call observation of an internal module's contract call, in front of the boundary. */
    private final class Observed implements MethodInterceptor {
        private final String module;
        private final Provided provided;

        Observed(String module, Provided provided) {
            this.module = module;
            this.provided = provided;
        }

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            Class<?> contract = provided.contractOf(invocation.getMethod());
            // the container's invocation of an exposed module's route handler is not a contract call (D-86)
            boolean handler = WEB && RouteMark.consume(invocation.getThis(), invocation.getMethod());
            CallObserver observing = contract == null || handler ? null : observer();
            try {
                return observing == null ? invocation.proceed() : observing.observe(module, Mode.INTERNAL, contract,
                        invocation.getMethod().getName(), invocation::proceed);
            } catch (Throwable failure) {
                if (handler) {
                    // what the handler's body threw, as against what Spring raised around it (D-137)
                    RouteMark.thrown(failure);
                }
                throw failure;
            }
        }
    }

    /** The observer bean, looked up on the first call so none is created early; null when Topolith has none. */
    private CallObserver observer() {
        Optional<CallObserver> known = observer;
        if (known == null) {
            known = Optional.ofNullable(beanFactory.getBeanProvider(CallObserver.class).getIfAvailable());
            observer = known;
        }
        return known.orElse(null);
    }

    /**
     * Suspends the current transaction of each manager in turn (by bean name, so the order is stable), runs the call
     * outside all of them, then resumes every manager that was suspended, last first. A failure while suspending, in
     * the call or while resuming still resumes the others; the first failure propagates and later ones are added to
     * it as suppressed.
     */
    private static Object suspended(List<PlatformTransactionManager> managers, MethodInvocation invocation)
            throws Throwable {
        List<PlatformTransactionManager> suspended = new ArrayList<>();
        List<TransactionStatus> statuses = new ArrayList<>();
        Throwable failure = null;
        Object result = null;
        try {
            for (PlatformTransactionManager manager : managers) {
                statuses.add(manager.getTransaction(Suspension.NOT_SUPPORTED));
                suspended.add(manager);
            }
            result = invocation.proceed();
        } catch (Throwable e) {
            failure = e;
        }
        for (int i = suspended.size() - 1; i >= 0; i--) {
            try {
                if (failure == null) {
                    suspended.get(i).commit(statuses.get(i));
                } else {
                    suspended.get(i).rollback(statuses.get(i));
                }
            } catch (Throwable e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
        return result;
    }
}
