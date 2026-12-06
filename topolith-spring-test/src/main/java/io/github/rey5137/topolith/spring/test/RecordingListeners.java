package io.github.rey5137.topolith.spring.test;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;

/** Does not link the optional transactional listener implementation until spring-tx is present. */
final class RecordingListeners {
    private static final boolean TRANSACTIONS = ClassUtils.isPresent(
            "org.springframework.transaction.event.TransactionalEventListenerFactory",
            RecordingListeners.class.getClassLoader());

    private RecordingListeners() { }

    static void install(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        if (TRANSACTIONS) { RecordingTransactionalListeners.install(context, recorder); }
        recorder.capability("in-process-listener");
    }

    static Object configure(ModuleCallRecorder recorder, Object bean) {
        return TRANSACTIONS ? RecordingTransactionalListeners.configure(recorder, bean) : bean;
    }
}
