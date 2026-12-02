package io.github.rey5137.topolith.spring.cloud;

import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("cloud-stream")
class StreamErrorPolicyTest {
    @Test void ac_evt_36_native_backstop_retries_beyond_default_budget_and_never_commits_recovery() {
        var handler = (Handler) StreamErrorPolicy.create(Handler.class, 7);
        assertThat(handler.classifications).isEmpty();
        assertThat(handler.retryByDefault).isTrue();
        assertThat(handler.ackAfterHandle).isFalse();
        assertThat(handler.commitRecovered).isFalse();
        var execution = handler.backoff.start();
        for (int attempt = 0; attempt < 10; attempt++) {
            assertThat(execution.nextBackOff()).isEqualTo(7).isNotEqualTo(BackOffExecution.STOP);
        }
    }

    @Test void ac_evt_36_missing_native_policy_fails_closed_and_leaves_no_bean_on_repeated_attempts() throws Exception {
        try (var loader = new FilteredClassLoader("org.springframework.kafka")) {
            var beans = new DefaultListableBeanFactory();
            beans.setBeanClassLoader(loader);
            var policy = new StreamErrorPolicy(beans);
            for (int attempt = 0; attempt < 2; attempt++) {
                assertThatThrownBy(() -> policy.register("orders-in-0", 1000))
                        .isInstanceOf(UnsupportedOperationException.class)
                        .hasMessageContaining("requires an unbounded CommonErrorHandler");
                assertThat(beans.getSingletonCount()).isZero();
            }
        }
    }

    @Test void ac_evt_36_native_policy_does_not_replace_a_host_bean() {
        var beans = new DefaultListableBeanFactory();
        var hostHandler = new Object();
        beans.registerSingleton("orders-in-0_topolithErrorHandler", hostHandler);
        assertThatThrownBy(() -> new StreamErrorPolicy(beans).register("orders-in-0", 1000))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("Reserved bean");
        assertThat(beans.getSingleton("orders-in-0_topolithErrorHandler")).isSameAs(hostHandler);
    }

    @Test void ac_evt_36_native_policy_registration_is_idempotent_for_a_restarted_binding() {
        var beans = new DefaultListableBeanFactory();
        var policy = new StreamErrorPolicy(beans, () -> Handler.class);
        var first = policy.register("orders-in-0", 7);
        var handler = beans.getSingleton(first);
        assertThat(policy.register("orders-in-0", 999)).isEqualTo(first);
        assertThat(beans.getSingleton(first)).isSameAs(handler);
        assertThat(beans.getSingletonCount()).isEqualTo(1);
        assertThat(((Handler) handler).backoff.start().nextBackOff()).isEqualTo(7);
    }

    @Test void ac_evt_36_incompatible_native_handler_leaves_no_partial_registration() {
        var beans = new DefaultListableBeanFactory();
        var policy = new StreamErrorPolicy(beans, () -> IncompatibleHandler.class);
        assertThatThrownBy(() -> policy.register("orders-in-0", 1000))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasRootCauseInstanceOf(NoSuchMethodException.class);
        assertThat(beans.getSingletonCount()).isZero();
    }

    public static final class IncompatibleHandler {
        public IncompatibleHandler(BackOff backoff) { }
    }

    public static final class Handler {
        final BackOff backoff;
        Map<?, ?> classifications = Map.of(IllegalStateException.class, false);
        boolean retryByDefault;
        boolean ackAfterHandle = true;
        boolean commitRecovered = true;
        public Handler(BackOff backoff) { this.backoff = backoff; }
        public void setClassifications(Map<?, ?> value, boolean defaultValue) {
            classifications = value;
            retryByDefault = defaultValue;
        }
        public void setAckAfterHandle(boolean value) { ackAfterHandle = value; }
        public void setCommitRecovered(boolean value) { commitRecovered = value; }
    }
}
