package com.jrobertgardzinski.offboarding.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.orchestration.jdbc.JdbcTransactions;
import com.jrobertgardzinski.outbox.OutboxRepublisher;
import com.jrobertgardzinski.outbox.RepublisherSettings;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The saga's outbox as Main assembles it, on the dev H2 with the production migrations and Kafka's
 * own {@link MockProducer} in place of a broker: what the saga says is a row of the transaction
 * that decided it, the first attempt to send it waits for that transaction's commit, a rollback
 * takes the word along, and what a first attempt misses the relay sends after all.
 *
 * <p>These are the properties the Kafka loop used to keep by hand until 2026-11-28 (send after the
 * commit, mark once proven, re-send what was never marked) — proven here one level down, where
 * they now live: a row, a commit, a relay.
 */
@Epic("Infrastructure")
@Feature("Saga outbox")
class SagaOutboxTest {

    private static final UUID SAGA = UUID.fromString("5a6a0000-0000-0000-0000-0000000000aa");
    private static final UUID LEAVER = UUID.fromString("1ea0e400-0000-0000-0000-0000000000bb");

    private final DataSource pool = Database.migratedDataSource();
    private final JdbcTransactions engine = new JdbcTransactions(pool);
    private final SagaTopics topics = new SagaTopics("security-events", Map.of("memes-events", "memes"));

    @BeforeEach
    void cleanSlate() throws Exception {
        try (Connection connection = pool.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM offboarding_outbox");
        }
    }

    @AfterEach
    void clearTheTrace() {
        MDC.remove(KafkaLoop.CID_MDC);
    }

    @Test
    void a_word_is_a_row_of_its_transaction_and_leaves_only_after_the_commit() throws Exception {
        SagaOutbox outbox = outboxWith(RepublisherSettings.defaults(SagaOutbox.RETENTION));
        MockProducer<String, String> broker = acknowledgingBroker();
        outbox.dispatch().use(broker);
        List<Integer> sentWhileOpen = new ArrayList<>();

        outbox.transactions().inTransaction(() -> {
            outbox.announcer().commandMark(SAGA, LEAVER, "{\"memes\":\"DELETE\"}", "SELF");
            sentWhileOpen.add(broker.history().size());
            return null;
        });

        assertEquals(List.of(0), sentWhileOpen,
                "the word reached the producer before its transaction committed — a rollback then"
                        + " would have un-said a word somebody already heard");
        assertEquals(1, broker.history().size(), "the commit did not hand the word over");
        ProducerRecord<String, String> sent = broker.history().getFirst();
        assertEquals(SagaTopics.CONTENT_COMMANDS, sent.topic());
        assertEquals(LEAVER.toString(), sent.key(), "one leaver's commands share a partition");
        assertTrue(sent.value().contains("\"type\":\"PURGE_USER_CONTENT\""), sent.value());
        Row row = onlyRow();
        assertTrue(sent.value().contains("\"id\":\"" + row.id() + "\""),
                "the row's id is the message's id, so a redelivery is a recognisable duplicate");
        assertEquals(sent.value(), row.payload(), "what was sent is what the row keeps");

        OutboxRepublisher.Pass pass = outbox.republisher().runOnce();
        assertEquals(1, pass.marked(), "the broker's acknowledgement was never written down");
        assertNotNull(onlyRow().publishedAt(), "a delivered row is still owed");
    }

    @Test
    void a_rollback_takes_the_word_along() throws Exception {
        SagaOutbox outbox = outboxWith(RepublisherSettings.defaults(SagaOutbox.RETENTION));
        MockProducer<String, String> broker = acknowledgingBroker();
        outbox.dispatch().use(broker);

        assertThrows(IllegalStateException.class, () -> outbox.transactions().inTransaction(() -> {
            outbox.announcer().announcePurged(SAGA, LEAVER, "leaver@example.com", null);
            throw new IllegalStateException("the scenario failed after it spoke");
        }));

        assertEquals(List.of(), broker.history(), "a word left a transaction that never committed");
        assertEquals(0, rows().size(), "and its row outlived the rollback");
    }

    @Test
    void what_the_first_attempt_missed_the_relay_sends() throws Exception {
        // a minimum age of a millisecond: what the production minute is for (never to race a first
        // attempt still in flight) is not this test's question
        SagaOutbox outbox = outboxWith(new RepublisherSettings(Duration.ofMillis(1), Duration.ofSeconds(5),
                SagaOutbox.RETENTION, 500, 4, 500, Duration.ofSeconds(1), Duration.ofSeconds(5), 25));
        // no producer yet — a first attempt with nothing to send through, as after a crash between
        // the commit and the send, or a broker that was away
        outbox.transactions().inTransaction(() -> {
            outbox.announcer().commandRestore(SAGA, LEAVER);
            outbox.announcer().announcePurgeFailed(SAGA, LEAVER, "leaver@example.com", null, Set.of("memes"));
            return null;
        });
        assertEquals(2, rows().size());
        assertTrue(rows().stream().allMatch(row -> row.publishedAt() == null),
                "a word nobody sent was marked sent");

        MockProducer<String, String> broker = acknowledgingBroker();
        outbox.dispatch().use(broker);
        Thread.sleep(5);   // past the minimum age
        OutboxRepublisher.Pass pass = outbox.republisher().runOnce();

        assertEquals(2, pass.confirmed(), "the relay did not deliver what was owed");
        assertEquals(Set.of(SagaTopics.CONTENT_COMMANDS, SagaTopics.OFFBOARDING_EVENTS),
                Set.copyOf(broker.history().stream().map(ProducerRecord::topic).toList()),
                "the compensation and the verdict, each to its own audience");
        assertTrue(rows().stream().allMatch(row -> row.publishedAt() != null),
                "a delivered row is still owed");
    }

    @Test
    void a_mark_waits_until_the_broker_has_it_and_only_a_mark_counts() {
        SagaOutbox outbox = outboxWith(RepublisherSettings.defaults(SagaOutbox.RETENTION));
        UUID somebodyElse = UUID.randomUUID();
        // no producer yet: the process that wrote the row died before it could send it
        outbox.transactions().inTransaction(() -> {
            outbox.announcer().commandMark(SAGA, LEAVER, null, null);
            outbox.announcer().commandRestore(SAGA, somebodyElse);
            return null;
        });

        assertTrue(outbox.announcer().markStillWaiting(SAGA, LEAVER),
                "a committed mark nobody sent was taken for one the participants heard");
        assertEquals(false, outbox.announcer().markStillWaiting(UUID.randomUUID(), somebodyElse),
                "a waiting compensation was taken for a waiting mark");

        MockProducer<String, String> broker = acknowledgingBroker();
        outbox.dispatch().use(broker);
        outbox.transactions().inTransaction(() -> {
            outbox.announcer().commandMark(SAGA, somebodyElse, null, null);
            return null;
        });
        outbox.republisher().runOnce();

        assertEquals(false, outbox.announcer().markStillWaiting(SAGA, somebodyElse),
                "a mark the broker acknowledged still counts as waiting, so its case would never "
                        + "be judged");
    }

    @Test
    void every_word_carries_the_trace_of_the_record_it_answers_or_its_cases_own() throws Exception {
        SagaOutbox outbox = outboxWith(RepublisherSettings.defaults(SagaOutbox.RETENTION));
        MockProducer<String, String> broker = acknowledgingBroker();
        outbox.dispatch().use(broker);

        MDC.put(KafkaLoop.CID_MDC, "req-42");
        outbox.transactions().inTransaction(() -> {
            outbox.announcer().commandMark(SAGA, LEAVER, null, null);
            return null;
        });
        MDC.remove(KafkaLoop.CID_MDC);
        // the sweeper has no record to inherit from: its compensation and its verdict are named
        // after their saga — the SAME id for both, so an operator following the verdict finds the
        // command that was supposed to give the content back
        outbox.transactions().inTransaction(() -> {
            outbox.announcer().commandRestore(SAGA, LEAVER);
            outbox.announcer().announcePurgeFailed(SAGA, LEAVER, "leaver@example.com", null, Set.of());
            return null;
        });

        String minted = "saga-" + SAGA.toString().substring(0, 8);
        assertEquals(List.of("req-42", minted, minted),
                broker.history().stream().map(SagaOutboxTest::cidHeader).toList());
        assertTrue(broker.history().stream().map(SagaOutboxTest::cidHeader)
                        .noneMatch(cid -> cid.contains("leaver")),
                "a correlation id must never carry personal data");
    }

    @Test
    void a_trace_the_row_cannot_hold_gives_way_to_the_cases_own() {
        String tooLong = "x".repeat(OutboxSagaAnnouncer.MAX_CID + 1);
        assertEquals("saga-" + SAGA.toString().substring(0, 8), OutboxSagaAnnouncer.cidFor(SAGA, tooLong),
                "a value the cid column cannot hold would fail the scenario's whole transaction,"
                        + " on every redelivery of the record");
        assertEquals("req-42", OutboxSagaAnnouncer.cidFor(SAGA, "req-42"));
    }

    private SagaOutbox outboxWith(RepublisherSettings settings) {
        return new SagaOutbox(pool, engine, topics, new ObjectMapper(), Clock.systemUTC(), settings);
    }

    private static MockProducer<String, String> acknowledgingBroker() {
        return new MockProducer<>(true, new StringSerializer(), new StringSerializer());
    }

    private static String cidHeader(ProducerRecord<String, String> record) {
        Header header = record.headers().lastHeader(KafkaLoop.CID_HEADER);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private record Row(String id, String payload, java.sql.Timestamp publishedAt) {
    }

    private Row onlyRow() throws Exception {
        List<Row> rows = rows();
        assertEquals(1, rows.size(), "expected exactly one outbox row, got " + rows);
        return rows.getFirst();
    }

    private List<Row> rows() throws Exception {
        List<Row> rows = new ArrayList<>();
        try (Connection connection = pool.getConnection();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT id, payload, published_at FROM offboarding_outbox ORDER BY created_at, id");
             ResultSet result = select.executeQuery()) {
            while (result.next()) {
                rows.add(new Row(result.getString(1), result.getString(2), result.getTimestamp(3)));
            }
        }
        return rows;
    }
}
