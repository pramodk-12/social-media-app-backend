package com.pramod.common.consumer;

import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoSocketException;
import com.mongodb.MongoTimeoutException;
import org.apache.kafka.common.errors.RetriableException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.support.converter.ConversionException;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.invocation.MethodArgumentResolutionException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

import java.time.DateTimeException;
import java.util.List;

/**
 * Why an event failed, which decides what retrying it can achieve.
 * <p>
 * The mistake this prevents: "retry 3 times, then dead-letter" for everything. During a two-minute
 * database outage that sends every event of those two minutes to the dead-letter topic, although
 * each of them would have succeeded a moment later. An outage is waited out instead; the partition
 * stops, consumer lag grows, and the ConsumerLag alert says so. Only an event that can never succeed
 * as it is goes to the dead-letter topic, and it goes at once rather than after pointless retries.
 */
public enum FailureKind {

    /** The infrastructure is down or busy; the same event succeeds once it recovers. Retried until it does. */
    TRANSIENT(transientBackOff()),

    /** The event itself cannot be processed: bad bytes, a missing or malformed field. Dead-lettered at once. */
    DATA(new FixedBackOff(0, 0)),

    /** Anything else, usually a bug: three quick retries (0.5 s, 1 s, 2 s), then the dead-letter topic. */
    UNKNOWN(unknownBackOff());

    private static final List<Class<? extends Throwable>> TRANSIENT_CAUSES = List.of(
            TransientDataAccessException.class,
            // Spring files this under "non-transient", meaning it cannot succeed until the resource
            // is back. For a consumer that is exactly the case to wait out
            DataAccessResourceFailureException.class,
            RecoverableDataAccessException.class,
            MongoSocketException.class,
            MongoTimeoutException.class,
            MongoNotPrimaryException.class,  // a replica-set election in progress
            RetriableException.class);       // Kafka's own "try again" errors

    private static final List<Class<? extends Throwable>> DATA_CAUSES = List.of(
            DeserializationException.class,
            MessageConversionException.class,
            ConversionException.class,
            MethodArgumentResolutionException.class,
            DateTimeException.class,
            IllegalArgumentException.class,
            NullPointerException.class,
            ClassCastException.class,
            // A unique index or a constraint said no: the same write will say no again
            NonTransientDataAccessException.class);

    private final BackOff backOff;

    FailureKind(BackOff backOff) {
        this.backOff = backOff;
    }

    /** How long to wait between attempts, and when to give up. */
    public BackOff backOff() {
        return backOff;
    }

    /**
     * Looks through the whole cause chain: the listener's exception arrives wrapped by Spring.
     * Transient wins over data, so a timeout reported through a conversion layer is still waited out.
     */
    public static FailureKind of(Throwable failure) {
        if (causedBy(failure, TRANSIENT_CAUSES)) {
            return TRANSIENT;
        }
        if (causedBy(failure, DATA_CAUSES)) {
            return DATA;
        }
        return UNKNOWN;
    }

    private static boolean causedBy(Throwable failure, List<Class<? extends Throwable>> kinds) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            for (Class<? extends Throwable> kind : kinds) {
                if (kind.isInstance(cause)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 1 s, 2 s, 4 s ... then every 30 s, with no limit: the partition waits for the outage to end. */
    private static BackOff transientBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 2.0);
        backOff.setMaxInterval(30_000);
        return backOff;
    }

    private static BackOff unknownBackOff() {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(500);
        backOff.setMultiplier(2.0);
        return backOff;
    }
}
