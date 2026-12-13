package com.pramod.common.consumer;

import com.pramod.common.events.Topics;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.kafka.support.KafkaHeaders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Sends dead letters back to the topic they came from, byte for byte, with their key and headers.
 * <p>
 * Safe only because every consumer is idempotent: a replayed event reaches every consumer group of
 * that topic again, not just the one that failed, and the others must treat it as the duplicate it
 * is. Only dead letters this service's own consumer groups produced are replayed; one topic's
 * dead-letter topic is shared by every service that consumes it.
 * <p>
 * A replayed event goes to the end of its partition, after any newer event for the same key. That
 * is the one ordering Phase 5 cannot keep, so consumers must also recognise a stale event, such as
 * a post's create replayed after its delete.
 * <p>
 * Progress is a consumer group per service ({@code <service>-dlq-replay}), committed only after
 * every resend is acknowledged. A replay that fails part-way commits nothing; running it again
 * resends the same records, which the consumers absorb as duplicates.
 */
public class DeadLetterReplayer {

    /** Added to every replayed record, so a consumer or a person can tell it apart. */
    public static final String REPLAYED_FROM = "dlq_replayed_from";

    private static final Duration POLL = Duration.ofMillis(500);
    private static final Duration DEADLINE = Duration.ofSeconds(60);
    private static final long SEND_TIMEOUT_SECONDS = 30;

    private final Map<String, Object> consumerConfigs;
    private final Map<String, Object> producerConfigs;

    public DeadLetterReplayer(Map<String, Object> kafkaConsumerConfigs, Map<String, Object> kafkaProducerConfigs,
                              String applicationName) {
        consumerConfigs = new HashMap<>(kafkaConsumerConfigs);
        consumerConfigs.put(ConsumerConfig.GROUP_ID_CONFIG, applicationName + "-dlq-replay");
        consumerConfigs.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        consumerConfigs.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerConfigs.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        consumerConfigs.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        producerConfigs = new HashMap<>(kafkaProducerConfigs);
        producerConfigs.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        producerConfigs.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
    }

    /**
     * @param replayed             sent back to {@code topic}
     * @param leftToOtherServices  dead letters of other services' consumer groups, passed over
     */
    public record Result(String deadLetterTopic, String topic, int replayed, int leftToOtherServices) {
    }

    /**
     * Replays every dead letter of {@code ownGroups} that arrived since the last replay, up to the
     * end of the dead-letter topic as it was when the replay started. A record that fails again
     * while the replay runs lands after that point and waits for the next replay, so a replay
     * always ends.
     */
    public Result replay(String topic, Set<String> ownGroups) {
        String deadLetterTopic = Topics.deadLetter(topic);
        int replayed = 0;
        int others = 0;
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(consumerConfigs);
             KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(producerConfigs)) {
            List<TopicPartition> partitions = partitions(consumer, deadLetterTopic);
            if (partitions.isEmpty()) {
                return new Result(deadLetterTopic, topic, 0, 0);
            }
            consumer.assign(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            startAfterLastReplay(consumer, partitions);

            List<Future<RecordMetadata>> sends = new ArrayList<>();
            long deadline = System.nanoTime() + DEADLINE.toNanos();
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < end.get(partition))) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Replay of " + deadLetterTopic + " did not reach the end within "
                            + DEADLINE + "; nothing was committed");
                }
                for (ConsumerRecord<byte[], byte[]> record : consumer.poll(POLL)) {
                    if (record.offset() >= end.get(new TopicPartition(record.topic(), record.partition()))) {
                        continue;
                    }
                    if (ownGroups.contains(text(record, KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP))) {
                        sends.add(producer.send(resend(record, topic)));
                        replayed++;
                    } else {
                        others++;
                    }
                }
            }
            producer.flush();
            for (Future<RecordMetadata> send : sends) {
                send.get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            consumer.commitSync(end.entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> new OffsetAndMetadata(e.getValue()))));
            return new Result(deadLetterTopic, topic, replayed, others);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Replay of " + deadLetterTopic + " interrupted; nothing was committed", e);
        } catch (Exception e) {
            if (e instanceof IllegalStateException ise) {
                throw ise;
            }
            throw new IllegalStateException("Replay of " + deadLetterTopic + " failed after " + replayed
                    + " resends; nothing was committed, so running it again resends them", e);
        }
    }

    /** Dead letters since this service's last replay, from every service's consumer groups. */
    public long sinceLastReplay(String topic) {
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(consumerConfigs)) {
            List<TopicPartition> partitions = partitions(consumer, Topics.deadLetter(topic));
            if (partitions.isEmpty()) {
                return 0;
            }
            Map<TopicPartition, Long> start = startOffsets(consumer, partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            return partitions.stream().mapToLong(partition -> end.get(partition) - start.get(partition)).sum();
        }
    }

    private static List<TopicPartition> partitions(KafkaConsumer<?, ?> consumer, String topic) {
        List<PartitionInfo> info = consumer.partitionsFor(topic);
        return info == null ? List.of()
                : info.stream().map(p -> new TopicPartition(topic, p.partition())).toList();
    }

    private static void startAfterLastReplay(KafkaConsumer<?, ?> consumer, List<TopicPartition> partitions) {
        startOffsets(consumer, partitions).forEach(consumer::seek);
    }

    /** Where the last replay stopped, or the beginning of the partition before the first one. */
    private static Map<TopicPartition, Long> startOffsets(KafkaConsumer<?, ?> consumer, List<TopicPartition> partitions) {
        Map<TopicPartition, OffsetAndMetadata> committed = consumer.committed(new HashSet<>(partitions));
        Map<TopicPartition, Long> beginning = consumer.beginningOffsets(partitions);
        return partitions.stream().collect(Collectors.toMap(Function.identity(), partition -> {
            OffsetAndMetadata last = committed.get(partition);
            return last == null ? beginning.get(partition) : Math.max(last.offset(), beginning.get(partition));
        }));
    }

    /**
     * The original record again: same key, so the same partition as before, and the same value and
     * headers, trace context and CloudEvents id included. Dropped: the failure details Spring added
     * (a second failure adds fresh ones) and a deserialization failure marker, which would make the
     * listener treat the resent record as undeserializable before even trying.
     */
    private static ProducerRecord<byte[], byte[]> resend(ConsumerRecord<byte[], byte[]> record, String topic) {
        ProducerRecord<byte[], byte[]> resend = new ProducerRecord<>(topic, null, record.key(), record.value());
        for (Header header : record.headers()) {
            if (!header.key().startsWith("kafka_dlt-") && !header.key().startsWith("springDeserializerException")) {
                resend.headers().add(header);
            }
        }
        resend.headers().add(REPLAYED_FROM, record.topic().getBytes(StandardCharsets.UTF_8));
        return resend;
    }

    private static String text(ConsumerRecord<?, ?> record, String header) {
        Header value = record.headers().lastHeader(header);
        return value == null ? null : new String(value.value(), StandardCharsets.UTF_8);
    }
}
