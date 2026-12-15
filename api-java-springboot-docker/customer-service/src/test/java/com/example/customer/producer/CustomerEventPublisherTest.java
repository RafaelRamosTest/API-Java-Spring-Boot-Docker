package com.example.customer.producer;

import com.example.customer.crypto.CustomerCipher;
import com.example.customer.dto.CustomerWriteEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerEventPublisherTest {
    @Test
    void publishesEncryptedEventAndKeepsPendingForRetry() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        CustomerCipher cipher = new CustomerCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        ObjectMapper json = new ObjectMapper();
        UUID id = UUID.randomUUID();
        String privateData = "{\"cpf\":\"12345678901\",\"nome\":\"Nome\"}";
        String encryptedPayload = cipher.encrypt(privateData, id.toString());
        var event = new CustomerWriteEvent(id, "CREATE", null, encryptedPayload);
        when(jdbc.query(contains("SKIP LOCKED"), any(RowMapper.class))).thenReturn(List.of(event));
        when(kafka.send(eq("customer-events"), eq(id.toString()), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("offline")));
        new CustomerEventPublisher(jdbc, kafka, "customer-events", cipher, json).dispatch();
        var sent = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("customer-events"), eq(id.toString()), sent.capture());
        assertFalse(sent.getValue().contains("12345678901"));
        assertFalse(sent.getValue().contains("Nome"));
        assertFalse(sent.getValue().contains("CREATE"));
        var decoded = json.readValue(cipher.decrypt(sent.getValue(), CustomerWriteEvent.context(id)),
                CustomerWriteEvent.class);
        assertEquals(event, decoded);
        assertEquals(privateData, cipher.decrypt(decoded.payload(), id.toString()));
        assertThrows(IllegalStateException.class,
                () -> cipher.decrypt(sent.getValue(), CustomerWriteEvent.context(UUID.randomUUID())));
        verify(jdbc).query(contains("status='PENDING'"), any(RowMapper.class));
    }
}
