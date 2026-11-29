package com.exemple.activity.logging;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.kafka.listener.RecordInterceptor;

import java.util.Map;

public class KafkaCorrelationInterceptor implements RecordInterceptor<Object, Object> {

    private final ThreadLocal<ContextSnapshot> previousContext = new ThreadLocal<>();

    private record ContextSnapshot(Map<String, String> values) {
    }

    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        previousContext.set(new ContextSnapshot(MDC.getCopyOfContextMap()));
        MDC.clear();
        Header header = record.headers().lastHeader(CorrelationContext.HEADER);
        MDC.put(CorrelationContext.MDC_KEY, CorrelationContext.fromHeader(header == null ? null : header.value()));
        return record;
    }

    @Override
    public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        restoreContext();
    }

    @Override
    public void failure(ConsumerRecord<Object, Object> record, Exception exception, Consumer<Object, Object> consumer) {
        restoreContext();
    }

    private void restoreContext() {
        ContextSnapshot snapshot = previousContext.get();
        if (snapshot == null) {
            return;
        }
        previousContext.remove();
        if (snapshot.values() == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(snapshot.values());
        }
    }
}
