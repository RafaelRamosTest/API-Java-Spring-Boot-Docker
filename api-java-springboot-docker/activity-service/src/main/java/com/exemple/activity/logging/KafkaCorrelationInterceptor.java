package com.exemple.activity.logging;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.kafka.listener.RecordInterceptor;

import java.util.Map;

/** Propaga a correlação de cada registro Kafka para o MDC durante seu processamento. */
public class KafkaCorrelationInterceptor implements RecordInterceptor<Object, Object> {

    private final ThreadLocal<ContextSnapshot> previousContext = new ThreadLocal<>();

    /** Guarda o contexto anterior da thread para restaurá-lo após o processamento. */
    private record ContextSnapshot(Map<String, String> values) {
    }

    /** Salva o MDC anterior e define a correlação a partir do último cabeçalho do registro. */
    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        // Isola o MDC do registro, guardando o contexto anterior da thread consumidora.
        previousContext.set(new ContextSnapshot(MDC.getCopyOfContextMap()));
        MDC.clear();
        // Usa o último cabeçalho de correlação ou gera um UUID se ele estiver ausente ou inválido.
        Header header = record.headers().lastHeader(CorrelationContext.HEADER);
        MDC.put(CorrelationContext.MDC_KEY, CorrelationContext.fromHeader(header == null ? null : header.value()));
        return record;
    }

    /** Restaura o contexto anterior ao final do processamento do registro. */
    @Override
    public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        restoreContext();
    }

    /** Restaura o contexto anterior quando o processamento do registro falha. */
    @Override
    public void failure(ConsumerRecord<Object, Object> record, Exception exception, Consumer<Object, Object> consumer) {
        restoreContext();
    }

    /** Remove o snapshot da thread e restaura o MDC, ou o limpa se antes estava vazio. */
    private void restoreContext() {
        // A restauração pode ser chamada mais de uma vez pelos callbacks do listener.
        ContextSnapshot snapshot = previousContext.get();
        if (snapshot == null) {
            return;
        }
        // Remove o snapshot do ThreadLocal para não reter dados entre registros.
        previousContext.remove();
        if (snapshot.values() == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(snapshot.values());
        }
    }
}
