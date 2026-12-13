package com.pramod.common.events;

/**
 * A fact one service publishes for the others, through the outbox.
 * <p>
 * Several kinds of event share one topic (post.events carries post.created and post.deleted), so
 * each record also says what it is: {@link #eventType()} becomes the record's {@code ce_type}
 * header. It is a plain method, not a getter, so it stays out of the JSON body.
 */
public interface DomainEvent {

    /** The CloudEvents type, e.g. {@code post.created}. */
    String eventType();
}
