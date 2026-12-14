package com.pramod.feed.posts;

import org.springframework.web.client.HttpServerErrorException;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.function.Predicate;

/**
 * Which failed calls to post-service are worth one more try: those where post-service never
 * started on the request, so trying again costs it nothing and may well succeed (another replica,
 * a restart that just finished).
 * <ul>
 *   <li>yes: the connection was refused or could not be opened in time;</li>
 *   <li>yes: 502 or 503, post-service (or something in front of it) saying "not now";</li>
 *   <li>no: a read timeout. post-service may be working on it, and the call has already used the
 *       time it is allowed; a retry would double the wait and add load to a struggling service;</li>
 *   <li>no: any other status. A 500 fails the same way again, a 4xx is our own mistake.</li>
 * </ul>
 * Named in resilience4j.retry.instances.post-service.retry-exception-predicate.
 */
public class RetryableStatsFailure implements Predicate<Throwable> {

    @Override
    public boolean test(Throwable failure) {
        if (failure instanceof HttpServerErrorException error) {
            int status = error.getStatusCode().value();
            return status == 502 || status == 503;
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
