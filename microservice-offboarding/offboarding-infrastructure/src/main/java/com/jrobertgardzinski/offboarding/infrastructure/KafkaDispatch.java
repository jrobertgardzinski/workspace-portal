package com.jrobertgardzinski.offboarding.infrastructure;

import com.jrobertgardzinski.outbox.Dispatch;
import com.jrobertgardzinski.outbox.DispatchOutcome;
import com.jrobertgardzinski.outbox.OutboxEvent;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;

/**
 * The outbox's send, on the producer {@link KafkaLoop} holds — the producer whose clocks
 * {@code /alive} is derived from, so the outbox's sends block no longer than the loop's ever did.
 *
 * <p>The two halves of the {@link Dispatch} contract, as this producer keeps them: the record is
 * handed over and the call returns (the producer's own {@code max.block.ms} is the only wait, and
 * the loop pins it); and the outcome is reported from the producer's completion callback, which
 * Kafka calls once the broker ACKNOWLEDGED the record or gave up on it — never on a flush, never on
 * a buffered send. Until 2026-11-28 the loop proved the same thing by flushing and then checking
 * every send's future, because {@code flush()} alone reports no delivery errors; the callback is
 * that check, one record at a time.
 *
 * <p>The correlation id rides the {@link KafkaLoop#CID_HEADER} header, from the id STORED with the
 * row ({@link OutboxEvent#cid()}) — never from the thread's context at send time, because the
 * republisher sends hours later from a thread whose context is somebody else's or nobody's.
 *
 * <p>No producer until the loop starts one ({@link #use}). Until then a send fails, which costs
 * nothing: the row stays unpublished and the republisher tries again.
 */
final class KafkaDispatch implements Dispatch {

    private volatile Producer<String, String> producer;

    /** The producer the loop started, from now on. */
    void use(Producer<String, String> producer) {
        this.producer = producer;
    }

    @Override
    public void send(OutboxEvent event, DispatchOutcome outcome) {
        Producer<String, String> producer = this.producer;
        if (producer == null) {
            outcome.failed(new IllegalStateException("no producer yet: the Kafka loop has not started"));
            return;
        }
        ProducerRecord<String, String> record =
                new ProducerRecord<>(event.topic(), event.key(), event.payload());
        if (event.cid() != null) {
            record.headers().add(KafkaLoop.CID_HEADER, event.cid().getBytes(StandardCharsets.UTF_8));
        }
        producer.send(record, (metadata, failure) -> {
            if (failure == null) {
                outcome.confirmed();
            } else {
                outcome.failed(failure);
            }
        });
    }
}
