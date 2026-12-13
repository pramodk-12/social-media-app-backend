package com.pramod.common.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pramod.common.events.PostCreatedEvent;
import com.pramod.common.events.Topics;
import com.pramod.common.observability.TraceContexts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OutboxTest {

    private final MongoOperations mongo = mock(MongoOperations.class);
    private final TraceContexts traceContexts = mock(TraceContexts.class);
    private final Outbox outbox = new Outbox(mongo, new ObjectMapper(), traceContexts);

    private final PostCreatedEvent event = new PostCreatedEvent("p1", "u1", "hi", "2026-01-01T00:00:00Z");

    @AfterEach
    void leaveTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void append_outsideATransaction_isRefused() {
        assertThatThrownBy(() -> outbox.append(Topics.POST_EVENTS, "p1", event))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(mongo);
    }

    @Test
    void append_recordsTheEnvelope_theKey_andTheRequestTrace() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(traceContexts.current()).thenReturn(Map.of("traceparent", "00-abc-def-01"));

        outbox.append(Topics.POST_EVENTS, "p1", event);

        ArgumentCaptor<OutboxEvent> row = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(mongo).insert(row.capture());
        assertThat(row.getValue().getEventId()).isNotBlank();
        assertThat(row.getValue().getEventType()).isEqualTo("post.created");
        assertThat(row.getValue().getTopic()).isEqualTo("post.events");
        assertThat(row.getValue().getMessageKey()).isEqualTo("p1");
        assertThat(row.getValue().getPayloadType()).isEqualTo(PostCreatedEvent.class.getName());
        // The type travels in a header, not in the body
        assertThat(row.getValue().getPayload()).contains("\"postId\":\"p1\"").doesNotContain("eventType");
        assertThat(row.getValue().getStatus()).isEqualTo(OutboxEvent.STATUS_NEW);
        assertThat(row.getValue().getTraceContext()).containsKey("traceparent");
    }

    @Test
    void leaseTtl_outlivesSeveralRounds_andNeverDropsBelowThirtySeconds() {
        assertThat(new OutboxProperties(true, java.time.Duration.ofSeconds(5), 100, java.time.Duration.ofDays(7)).leaseTtl())
                .hasSeconds(30);
        assertThat(new OutboxProperties(true, java.time.Duration.ofMinutes(1), 100, java.time.Duration.ofDays(7)).leaseTtl())
                .hasMinutes(3);
    }
}
