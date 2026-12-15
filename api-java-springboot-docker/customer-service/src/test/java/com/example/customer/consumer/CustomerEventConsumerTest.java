package com.example.customer.consumer;

import com.example.customer.crypto.CustomerCipher;
import com.example.customer.dto.CustomerWriteEvent;
import com.example.customer.service.CustomerOperations;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerEventConsumerTest {
    private final CustomerOperations operations = mock(CustomerOperations.class);
    private final CustomerCipher cipher = new CustomerCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    private final ObjectMapper json = new ObjectMapper();
    private final CustomerEventConsumer consumer = new CustomerEventConsumer(operations, cipher, json);

    @Test
    void acceptsAuthenticatedEventAndRejectsTampering() throws Exception {
        UUID id = UUID.randomUUID();
        var event = new CustomerWriteEvent(id, "CREATE", null, "encrypted-payload");
        String message = cipher.encrypt(json.writeValueAsString(event), CustomerWriteEvent.context(id));
        consumer.consume(message, id.toString());
        consumer.consume(message, UUID.randomUUID().toString());
        consumer.consume(message, null);
        consumer.consume("invalid", id.toString());
        consumer.consume(message, "invalid");
        verify(operations).process(event);
        verifyNoMoreInteractions(operations);
    }

    @Test
    void propagatesFailureWithoutSensitiveExceptionMessage() throws Exception {
        UUID id = UUID.randomUUID();
        var event = new CustomerWriteEvent(id, "CREATE", null, "encrypted-payload");
        String message = cipher.encrypt(json.writeValueAsString(event), CustomerWriteEvent.context(id));
        doThrow(new IllegalStateException("private database data")).when(operations).process(event);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> consumer.consume(message, id.toString()));
        assertFalse(error.toString().contains("private database data"));
        assertNull(error.getCause());
    }
}
