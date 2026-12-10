package io.github.rey5137.topolith.spring.test;

import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.TypeReference;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** Keeps fixed classpath probes visible to native images without retaining optional members. */
class SpringTestRuntimeHints implements RuntimeHintsRegistrar {
    private static final List<String> PROBED_TYPES = List.of(
            "io.micrometer.context.ContextSnapshotFactory",
            "org.junit.platform.launcher.LauncherSession",
            "tools.jackson.databind.json.JsonMapper",
            "io.micrometer.observation.ObservationHandler",
            "io.micrometer.observation.ObservationRegistry",
            "org.mockito.MockingDetails",
            "org.mockito.Mockito",
            "org.springframework.http.HttpStatus",
            "org.springframework.transaction.support.TransactionSynchronizationManager",
            "org.springframework.transaction.event.TransactionalEventListenerFactory",
            "org.springframework.web.bind.annotation.ResponseStatus",
            "org.springframework.web.client.RestClient",
            "org.springframework.boot.resttestclient.TestRestTemplate",
            "org.springframework.test.web.servlet.client.RestTestClient",
            "org.springframework.web.reactive.function.client.WebClient",
            "org.springframework.web.reactive.DispatcherHandler",
            "reactor.core.scheduler.Schedulers",
            "reactor.core.publisher.Mono",
            "org.springframework.test.web.reactive.server.WebTestClient",
            "jakarta.servlet.Filter",
            "org.springframework.web.servlet.DispatcherServlet",
            "org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder",
            "org.springframework.boot.web.servlet.FilterRegistrationBean",
            "org.apache.hc.client5.http.classic.HttpClient",
            "reactor.netty.http.client.HttpClient",
            "org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer");

    // Probed only by the data-ownership check, so hinted only for a context that installs it.
    private static final List<String> OWNERSHIP_PROBED_TYPES = List.of(
            "jakarta.servlet.http.HttpServletRequest",
            "jakarta.persistence.EntityManagerFactory",
            "org.flywaydb.core.Flyway",
            MigrationOwnership.FLYWAY_INITIALIZER,
            MigrationOwnership.LIQUIBASE,
            "org.springframework.jdbc.datasource.DelegatingDataSource",
            "org.springframework.orm.jpa.EntityManagerFactoryInfo");

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        registerPresenceHints(hints, classLoader);
    }

    static final class RecordingHints
            implements org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor {
        @Override
        public org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution processAheadOfTime(
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory) {
            if (!factory.containsBeanDefinition(TopolithContextCustomizerFactory.RecordingBootstrap.class.getName())) {
                return null;
            }
            return (generation, code) ->
                    registerRecordingHints(generation.getRuntimeHints(), factory.getBeanClassLoader());
        }
    }

    static final class DataOwnershipHints
            implements org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor {
        @Override
        public org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution processAheadOfTime(
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory) {
            if (!factory.containsBeanDefinition(DataOwnership.class.getName())) return null;
            boolean jdbc = factory.getBeanNamesForType(DataSource.class, true, false).length > 0;
            return (generation, code) -> {
                var hints = generation.getRuntimeHints();
                registerOwnershipPresenceHints(hints, factory.getBeanClassLoader());
                if (!jdbc) return;
                for (var type : List.of(java.sql.Connection.class, java.sql.Statement.class,
                        java.sql.PreparedStatement.class, java.sql.CallableStatement.class,
                        java.sql.DatabaseMetaData.class, java.sql.ResultSet.class)) {
                    hints.proxies().registerJdkProxy(type);
                    hints.reflection().registerType(type, MemberCategory.INVOKE_PUBLIC_METHODS);
                }
                var fields = Map.of(MigrationOwnership.FLYWAY_INITIALIZER, MigrationOwnership.INITIALIZER_FLYWAY,
                        MigrationOwnership.LIQUIBASE, MigrationOwnership.LIQUIBASE_PARAMETERS);
                fields.forEach((name, field) -> {
                    if (!ClassUtils.isPresent(name, factory.getBeanClassLoader())) return;
                    // A runner version without the field is read as unavailable; hint only a field that exists.
                    var runner = ClassUtils.resolveClassName(name, factory.getBeanClassLoader());
                    if (ReflectionUtils.findField(runner, field) != null) {
                        hints.reflection().registerType(TypeReference.of(name), type -> type.withField(field));
                    }
                });
            };
        }
    }

    private static void registerRecordingHints(RuntimeHints hints, ClassLoader classLoader) {
        for (String name : List.of("org.springframework.test.web.reactive.server.WebTestClient",
                "org.springframework.test.web.servlet.client.RestTestClient")) {
            if (ClassUtils.isPresent(name, classLoader)) {
                hints.proxies().registerJdkProxy(TypeReference.of(name));
                hints.reflection().registerType(TypeReference.of(name), MemberCategory.INVOKE_PUBLIC_METHODS);
            }
        }
        String customizer = "org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer";
        if (ClassUtils.isPresent(customizer, classLoader)) {
            hints.proxies().registerJdkProxy(TypeReference.of(customizer),
                    TypeReference.of("org.springframework.core.Ordered"));
        }
        for (String name : List.of("org.springframework.test.web.reactive.server.DefaultWebTestClientBuilder",
                "org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor",
                "org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler",
                "org.springframework.scheduling.concurrent.ExecutorConfigurationSupport",
                "org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler$DelegatingRunnableScheduledFuture",
                "org.springframework.core.task.SimpleAsyncTaskExecutor",
                "org.springframework.core.task.SimpleAsyncTaskExecutor$TaskTrackingRunnable",
                "org.springframework.aop.framework.AbstractAdvisingBeanPostProcessor",
                "org.springframework.aop.interceptor.AsyncExecutionAspectSupport",
                "org.springframework.context.event.EventListenerMethodProcessor",
                "org.springframework.test.web.servlet.client.DefaultRestTestClientBuilder",
                "org.springframework.web.reactive.function.client.DefaultWebClientBuilder",
                "org.springframework.web.client.DefaultRestClientBuilder",
                "org.springframework.http.client.AbstractClientHttpRequestFactoryWrapper",
                "org.springframework.http.client.JdkClientHttpRequestFactory",
                "org.springframework.http.client.SimpleClientHttpRequestFactory",
                "org.springframework.http.client.SimpleClientHttpRequest",
                "org.springframework.http.client.HttpComponentsClientHttpRequest",
                "org.apache.hc.client5.http.impl.classic.InternalHttpClient",
                "org.apache.hc.client5.http.impl.classic.ExecChainElement",
                "org.springframework.http.client.reactive.ReactorClientHttpConnector",
                "org.springframework.boot.resttestclient.TestRestTemplate",
                "org.springframework.http.client.reactive.JdkClientHttpConnector")) {
            hints.reflection().registerTypeIfPresent(classLoader, name,
                    MemberCategory.ACCESS_DECLARED_FIELDS, MemberCategory.INVOKE_DECLARED_METHODS);
        }
    }

    void registerPresenceHints(RuntimeHints hints, ClassLoader classLoader) {
        PROBED_TYPES.forEach(name -> hints.reflection().registerTypeIfPresent(classLoader, name));
    }

    static void registerOwnershipPresenceHints(RuntimeHints hints, ClassLoader classLoader) {
        OWNERSHIP_PROBED_TYPES.forEach(name -> hints.reflection().registerTypeIfPresent(classLoader, name));
    }
}
