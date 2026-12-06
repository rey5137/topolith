package io.github.rey5137.topolith.spring.test;

import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.springframework.aop.Advisor;
import org.springframework.aop.framework.AbstractAdvisingBeanPostProcessor;
import org.springframework.aop.interceptor.AsyncExecutionAspectSupport;
import org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.function.SingletonSupplier;

/** Decorates Spring's lazily resolved default without changing executor selection or exception handling. */
final class RecordingAsync {
    private RecordingAsync() { }

    static void configure(ModuleCallRecorder recorder, Object bean, String beanName) {
        if (!(bean instanceof AsyncAnnotationBeanPostProcessor)) { return; }
        recorder.reflection.configure(bean, beanName, () -> {
            var advisorField = recorder.reflection.field(AbstractAdvisingBeanPostProcessor.class, "advisor",
                    Advisor.class);
            var executorField = recorder.reflection.field(AsyncExecutionAspectSupport.class, "defaultExecutor",
                    Supplier.class);
            var advisor = (Advisor) ReflectionUtils.getField(advisorField, bean);
            if (advisor == null || !(advisor.getAdvice() instanceof AsyncExecutionAspectSupport advice)) { return; }
            var original = (Supplier<?>) ReflectionUtils.getField(executorField, advice);
            if (original instanceof Captured) { return; }
            ReflectionUtils.setField(executorField, advice, new Captured(recorder, original));
        });
    }

    private static final class Captured extends SingletonSupplier<Executor> {
        Captured(ModuleCallRecorder recorder, Supplier<?> original) {
            super(() -> {
                var executor = (Executor) original.get();
                return executor == null || recorder.reflection.skipped(executor)
                        ? executor : RecordingExecutors.adapt(recorder, executor);
            }, null);
        }
    }
}
