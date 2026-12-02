package io.github.rey5137.topolith.spring.boot.eventfixture.listener;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api.Created;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@AutoConfiguration
public class ListenerConfiguration {
    @Bean
    public Collector receiver(@Value("${event.shape:valid}") String shape) {
        return switch (shape) {
            case "plain" -> new Plain();
            case "missingAsync" -> new MissingAsync();
            case "beforeCommit" -> new BeforeCommit();
            case "modulith" -> new Modulith();
            case "payload" -> new Payload();
            case "inheritedPayload" -> new InheritedPayload();
            case "validPayload" -> new ValidPayload();
            case "unrelatedPayload" -> new UnrelatedPayload();
            default -> new Valid();
        };
    }

    public record Receipt(Created event, String thread, boolean transaction) { }

    public abstract static class Collector {
        private final BlockingQueue<Receipt> received = new LinkedBlockingQueue<>();
        protected void collect(Created event) {
            received.add(new Receipt(event, Thread.currentThread().getName(),
                    TransactionSynchronizationManager.isActualTransactionActive()));
        }
        public Receipt take(long milliseconds) throws InterruptedException {
            return received.poll(milliseconds, TimeUnit.MILLISECONDS);
        }
    }

    public static class Plain extends Collector {
        @EventListener public void receive(Created event) { collect(event); }
    }
    public static class Payload extends Collector {
        @EventListener public void receive(PayloadApplicationEvent<Created> event) { collect(event.getPayload()); }
    }
    public static class UnrelatedPayload extends Collector {
        @EventListener public void receive(PayloadApplicationEvent<String> event) { }
    }
    public abstract static class GenericPayload<T> extends Collector {
        @EventListener public void receive(PayloadApplicationEvent<T> event) { }
    }
    public static class InheritedPayload extends GenericPayload<Created> { }
    public static class ValidPayload extends Collector {
        @Async @TransactionalEventListener
        public void receive(PayloadApplicationEvent<Created> event) { collect(event.getPayload()); }
    }
    public static class MissingAsync extends Collector {
        @TransactionalEventListener public void receive(Created event) { collect(event); }
    }
    public static class BeforeCommit extends Collector {
        @Async @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
        public void receive(Created event) { collect(event); }
    }
    public static class Valid extends Collector {
        @Async @TransactionalEventListener
        public void receive(Created event) { collect(event); }
    }
    public static class Modulith extends Collector {
        @ApplicationModuleListener public void receive(Created event) { collect(event); }
    }
}
