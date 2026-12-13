package com.pramod.common.consumer;

import com.mongodb.MongoTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.util.backoff.BackOffExecution;

import java.time.format.DateTimeParseException;

import static org.assertj.core.api.Assertions.assertThat;

class FailureKindTest {

    @Test
    void anOutage_isTransient_evenWrappedTheWaySpringHandsItOver() {
        var mongoDown = new DataAccessResourceFailureException("Timed out",
                new MongoTimeoutException("Timed out after 30000 ms while waiting to connect"));

        assertThat(FailureKind.of(new ListenerExecutionFailedException("Listener failed", mongoDown)))
                .isEqualTo(FailureKind.TRANSIENT);
    }

    @Test
    void anEventThatCannotBeRead_isData() {
        var badDate = new DateTimeParseException("Text 'not-a-date' could not be parsed", "not-a-date", 0);

        assertThat(FailureKind.of(new ListenerExecutionFailedException("Listener failed", badDate)))
                .isEqualTo(FailureKind.DATA);
        assertThat(FailureKind.of(new DeserializationException("bad bytes", new byte[0], false, null)))
                .isEqualTo(FailureKind.DATA);
        // A unique index said no: the same write will say no again
        assertThat(FailureKind.of(new DuplicateKeyException("E11000"))).isEqualTo(FailureKind.DATA);
    }

    @Test
    void transientWinsOverData_soAnOutageReportedThroughAConversionLayerIsWaitedOut() {
        var wrapped = new IllegalArgumentException("conversion failed",
                new DataAccessResourceFailureException("connection refused"));

        assertThat(FailureKind.of(wrapped)).isEqualTo(FailureKind.TRANSIENT);
    }

    @Test
    void anythingElse_isUnknown() {
        assertThat(FailureKind.of(new IllegalStateException("bug"))).isEqualTo(FailureKind.UNKNOWN);
    }

    @Test
    void transientFailures_areRetriedWithoutLimit_atMostEvery30Seconds() {
        BackOffExecution backOff = FailureKind.TRANSIENT.backOff().start();
        long last = 0;
        for (int attempt = 0; attempt < 1_000; attempt++) {
            last = backOff.nextBackOff();
            assertThat(last).isNotEqualTo(BackOffExecution.STOP);
        }
        assertThat(last).isEqualTo(30_000);
    }

    @Test
    void dataFailures_areNotRetried() {
        assertThat(FailureKind.DATA.backOff().start().nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }

    @Test
    void unknownFailures_getThreeQuickRetries() {
        BackOffExecution backOff = FailureKind.UNKNOWN.backOff().start();

        assertThat(backOff.nextBackOff()).isEqualTo(500);
        assertThat(backOff.nextBackOff()).isEqualTo(1_000);
        assertThat(backOff.nextBackOff()).isEqualTo(2_000);
        assertThat(backOff.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }
}
