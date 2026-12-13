package com.pramod.common.events;

import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;

import java.nio.charset.StandardCharsets;

/**
 * The event envelope: CloudEvents 1.0 attributes in Kafka record headers ("binary content mode" of
 * the CloudEvents Kafka binding). The body stays the plain event JSON, so consumers keep receiving
 * typed objects, while every record still says what it is, where it came from and when it happened.
 *
 * @see <a href="https://github.com/cloudevents/spec/blob/v1.0.2/cloudevents/bindings/kafka-protocol-binding.md">CloudEvents Kafka binding</a>
 */
public final class EventHeaders {

    /** Unique per event and fixed when the outbox row is written: a resend carries the same id. */
    public static final String ID = "ce_id";
    /** The service that produced it, e.g. /post-service. */
    public static final String SOURCE = "ce_source";
    /** What happened, e.g. post.created. */
    public static final String TYPE = "ce_type";
    /** The aggregate it is about; also the record key. */
    public static final String SUBJECT = "ce_subject";
    /** When it happened: the commit that wrote it, not when it was sent. */
    public static final String TIME = "ce_time";
    public static final String SPEC_VERSION = "ce_specversion";
    public static final String CONTENT_TYPE = "content-type";

    public static final String SPEC_VERSION_1_0 = "1.0";

    private EventHeaders() {
    }

    /** A header's value as text, or null when the record has no such header. */
    public static String value(Headers headers, String name) {
        Header header = headers.lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
