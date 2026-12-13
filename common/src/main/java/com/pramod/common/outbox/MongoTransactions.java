package com.pramod.common.outbox;

import com.mongodb.MongoException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Runs work in one MongoDB transaction, and runs it again when MongoDB says the failure was
 * transient.
 * <p>
 * Two transactions that write the same document or unique key at the same moment do not wait for
 * each other: the second fails at once with a write conflict labelled
 * {@code TransientTransactionError}, and MongoDB's documented answer is to retry the whole
 * transaction. On the retry the first has committed, so the second sees the real outcome: a
 * duplicate key (409) for a taken username, a no-op for an existing follow.
 */
public class MongoTransactions {

    private static final Logger log = LoggerFactory.getLogger(MongoTransactions.class);

    private static final int MAX_ATTEMPTS = 5;

    private final TransactionTemplate transactionTemplate;

    public MongoTransactions(PlatformTransactionManager transactionManager) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public <T> T execute(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return transactionTemplate.execute(status -> work.get());
            } catch (RuntimeException e) {
                if (attempt == MAX_ATTEMPTS || !isTransient(e)) {
                    throw e;
                }
                log.debug("Transient transaction failure on attempt {}, retrying: {}", attempt, e.getMessage());
                backOff(attempt);
            }
        }
    }

    public void run(Runnable work) {
        execute(() -> {
            work.run();
            return null;
        });
    }

    static boolean isTransient(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof MongoException mongo
                    && mongo.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) {
                return true;
            }
        }
        return false;
    }

    // A few milliseconds, randomised, so the transactions that collided do not collide again
    private static void backOff(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(5L * attempt, 20L * attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying a transaction", e);
        }
    }
}
