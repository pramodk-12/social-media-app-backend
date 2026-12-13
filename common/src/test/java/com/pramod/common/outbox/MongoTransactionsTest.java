package com.pramod.common.outbox;

import com.mongodb.MongoException;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.UncategorizedMongoDbException;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class MongoTransactionsTest {

    private final MongoTransactions transactions = new MongoTransactions(mock(PlatformTransactionManager.class));

    @Test
    void aWriteConflict_isRetried_untilTheTransactionGoesThrough() {
        AtomicInteger attempts = new AtomicInteger();

        String result = transactions.execute(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw writeConflict();
            }
            return "committed";
        });

        assertThat(result).isEqualTo("committed");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void otherFailures_areNotRetried() {
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> transactions.run(() -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("a bug, not contention");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void retriesAreBounded() {
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> transactions.run(() -> {
            attempts.incrementAndGet();
            throw writeConflict();
        })).isInstanceOf(UncategorizedMongoDbException.class);
        assertThat(attempts).hasValue(5);
    }

    /** What Spring Data surfaces when two transactions write the same key at once. */
    private static RuntimeException writeConflict() {
        MongoException conflict = new MongoException(112, "WriteConflict");
        conflict.addLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL);
        return new UncategorizedMongoDbException("Write conflict", conflict);
    }
}
