package com.pramod.common.consumer;

import com.pramod.common.events.EventHeaders;
import com.pramod.common.events.Topics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parks a record that cannot be processed on {@code <topic>.dlq}, in the partition with the same
 * number, so the events behind it keep flowing. Nothing is dropped: the dead letter keeps the
 * original key, value and headers (the trace context and CloudEvents id included), and Spring adds
 * why it failed and which consumer group failed on it, which is what replay filters on.
 * <p>
 * Publishing comes first and counting second: if the dead-letter topic cannot be written, the error
 * handler retries the record rather than recording a dead letter that does not exist.
 */
@Slf4j
public class DeadLetterRecoverer implements ConsumerRecordRecoverer, DisposableBean {

    private final DefaultKafkaProducerFactory<String, byte[]> rawProducers;
    private final DeadLetterPublishingRecoverer publisher;
    private final MeterRegistry meterRegistry;
    private final ConsumedTopics consumedTopics;

    public DeadLetterRecoverer(KafkaOperations<?, ?> kafkaTemplate, ProducerFactory<?, ?> producerFactory,
                               MeterRegistry meterRegistry, ConsumedTopics consumedTopics) {
        this.meterRegistry = meterRegistry;
        this.consumedTopics = consumedTopics;
        // A record that failed to deserialize has no value object, only its original bytes. The
        // JSON template would publish those as a base64 string, so they go through a byte template
        // and arrive in the dead-letter topic exactly as they were sent
        this.rawProducers = new DefaultKafkaProducerFactory<>(producerFactory.getConfigurationProperties(),
                new StringSerializer(), new ByteArraySerializer());
        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, new KafkaTemplate<>(rawProducers));
        templates.put(Object.class, kafkaTemplate);
        this.publisher = new DeadLetterPublishingRecoverer(templates, (record, failure) ->
                // Same partition number for the event topics, whose dead-letter topics are declared
                // with as many partitions; anything else lets Kafka choose
                new TopicPartition(Topics.deadLetter(record.topic()),
                        Topics.ALL.contains(record.topic()) ? record.partition() : -1));
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception failure) {
        publisher.accept(record, failure);
        counter(meterRegistry, record.topic()).increment();
        log.error("Dead-lettered {} {} (key {}) from {}-{}@{}: {} failure: {}",
                EventHeaders.value(record.headers(), EventHeaders.TYPE),
                EventHeaders.value(record.headers(), EventHeaders.ID),
                record.key(), record.topic(), record.partition(), record.offset(),
                FailureKind.of(failure), rootMessage(failure));
    }

    /**
     * Every dead letter is an event some user's data is missing; alerting on this counter is how
     * anyone finds out. Registered at zero for each consumed topic once the listeners exist:
     * Prometheus cannot see the first increase of a series that appears with the value 1.
     */
    @EventListener(ApplicationStartedEvent.class)
    public void countFromZero() {
        consumedTopics.topics().forEach(topic -> counter(meterRegistry, topic));
    }

    static Counter counter(MeterRegistry meterRegistry, String topic) {
        return Counter.builder("kafka.dlq.records")
                .description("Records sent to a dead-letter topic after retries ran out")
                .tag("topic", topic)
                .register(meterRegistry);
    }

    private static String rootMessage(Throwable failure) {
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    @Override
    public void destroy() {
        rawProducers.destroy();
    }
}
