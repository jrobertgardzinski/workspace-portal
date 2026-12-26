package com.jrobertgardzinski.offboarding.infrastructure;

import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.offboarding.domain.Observation;
import com.jrobertgardzinski.offboarding.domain.AccountFate;
import com.jrobertgardzinski.offboarding.domain.Decided;
import com.jrobertgardzinski.offboarding.domain.Opening;
import com.jrobertgardzinski.offboarding.domain.Recorded;
import com.jrobertgardzinski.offboarding.domain.SweepResult;
import com.jrobertgardzinski.offboarding.application.EventsRouter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.offboarding.domain.SagaStore;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.jdbc.JdbcTransactions;
import com.jrobertgardzinski.outbox.RepublisherSettings;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link KafkaLoop} against a REAL broker (Testcontainers, the same apache/kafka the compose
 * stack runs) — pinning the transport guarantees the unit tests cannot see: what the saga says
 * reaching the broker through the outbox, the relay delivering a row that a crash or a refusing
 * broker kept from its first attempt, the offset moving PAST a dropped poison pill so a restart
 * never replays it, the rewind-and-backoff that survives an infrastructure outage without
 * losing or double-processing records, and /health's stall detection once a loop stops passing.
 * Saga state and the outbox live in the real {@link JdbcSagaStore} and {@link SagaOutbox} over
 * the dev H2 — the same Flyway schema as production — and the router is the one
 * {@link Main#router} assembles, so each scenario's change and its words share a transaction here
 * exactly as they do in production.
 *
 * <p>One broker per class (container start dwarfs every test); per-test input topics keep the
 * loops' subscriptions disjoint, and per-test emails keep the shared command/outcome topics
 * readable. Skipped where docker is absent, like memes' MinIO round-trip.
 */
@Epic("Infrastructure")
@Feature("Kafka transport")
@Testcontainers(disabledWithoutDocker = true)
class KafkaLoopIntegrationTest {

    @Container
    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:4.3.1"))
                    // join new consumer groups immediately; the default 3s delay only adds flake room
                    .withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0");

    /** The loop's hardcoded consumer group (see KafkaLoop.consumerProps). */
    private static final String LOOP_GROUP = "offboarding";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** The watcher the loops under test state their facts to — and the one /metrics reads. */
    private final ExportedObservations observations = new ExportedObservations();
    private static final Duration GENEROUS = Duration.ofSeconds(30);

    private static KafkaProducer<String, String> testProducer;
    private static AdminClient admin;

    /**
     * The relay's dials for these tests: the library's defaults but for the minimum age (a second
     * instead of the production minute) and the backoff (a second doubling to five), so "the relay
     * delivers it after all" takes seconds. What the minute is for — never racing a first attempt
     * still in flight — costs these tests at most a duplicate, and they count no duplicates of it.
     */
    private static final RepublisherSettings QUICK_RELAY = new RepublisherSettings(Duration.ofSeconds(1),
            Duration.ofSeconds(5), SagaOutbox.RETENTION, 500, 4, 500, Duration.ofSeconds(1),
            Duration.ofSeconds(5), 25);

    private final DataSource dataSource = Database.migratedDataSource();
    private final JdbcTransactions engine = new JdbcTransactions(dataSource);
    private final JdbcSagaStore store = new JdbcSagaStore(engine.dataSource());
    private final List<KafkaLoop> loops = new ArrayList<>();

    @BeforeAll
    static void broker() {
        Properties producerProps = new Properties();
        producerProps.put("bootstrap.servers", KAFKA.getBootstrapServers());
        producerProps.put("key.serializer", "org.apache.kafka.common.serialization.StringSerializer");
        producerProps.put("value.serializer", "org.apache.kafka.common.serialization.StringSerializer");
        testProducer = new KafkaProducer<>(producerProps);
        Properties adminProps = new Properties();
        adminProps.put("bootstrap.servers", KAFKA.getBootstrapServers());
        admin = AdminClient.create(adminProps);
    }

    @AfterAll
    static void closeBroker() {
        if (testProducer != null) {
            testProducer.close();
        }
        if (admin != null) {
            admin.close();
        }
    }

    @BeforeEach
    void cleanSlate() throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM offboarding_outbox");
            statement.executeUpdate("DELETE FROM offboarding_confirmations");
            statement.executeUpdate("DELETE FROM offboarding_saga_facts");
            statement.executeUpdate("DELETE FROM offboarding_sagas");
        }
    }

    @AfterEach
    void stopLoops() {
        loops.forEach(KafkaLoop::shutdown);
        loops.clear();
    }

    // ------------------------------------------------------------------ (a) the happy path

    @Test
    void a_deletion_fact_becomes_a_command_and_all_confirmations_become_the_outcome() throws Exception {
        String run = run();
        String email = "happy-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        String commentsTopic = "comments-events-" + run;
        createTopics(facts, memesTopic, commentsTopic,
                SagaTopics.CONTENT_COMMANDS, SagaTopics.OFFBOARDING_EVENTS);
        // the sweeper ticks often so the relay does — the relay is what writes down the broker's
        // acknowledgements — and finds nothing overdue in a five-minute timeout
        startLoop(store, facts, Map.of(memesTopic, "memes", commentsTopic, "comments"),
                Duration.ofMillis(300), new SweepOverdue(store, Duration.ofMinutes(5)));

        produce(facts, email, deletionFact(UUID.randomUUID(), email,
                ",\"policy\":{\"memes\":\"DELETE_ALL\"}"));

        JsonNode command = readMatching(SagaTopics.CONTENT_COMMANDS, Set.of(email), 1,
                GENEROUS, Duration.ZERO).getFirst();
        assertEquals("PURGE_USER_CONTENT", command.path("type").asText());
        UUID sagaId = UUID.fromString(command.path("sagaId").asText());
        assertEquals("DELETE_ALL", command.path("policy").path("memes").asText(),
                "the leaver's policy must ride the command verbatim");

        produce(memesTopic, email, confirmation(email, sagaId));
        produce(commentsTopic, email, confirmation(email, sagaId));

        JsonNode outcome = readMatching(SagaTopics.OFFBOARDING_EVENTS, Set.of(email), 1,
                GENEROUS, Duration.ZERO).getFirst();
        assertEquals("PORTAL_CONTENT_PURGED", outcome.path("type").asText());
        assertEquals(sagaId.toString(), outcome.path("caseId").asText(), "what identity's answer has to echo");

        produce(facts, email, "{\"id\":\"" + UUID.randomUUID() + "\",\"type\":\"ACCOUNT_GONE\","
                + "\"caseId\":\"" + sagaId + "\",\"version\":1}");

        // three rows — the mark, the verdict, the closure — each written with the change that
        // decided it, each acknowledged by the broker and written down as delivered
        awaitTrue("saga COMPLETED and everything it said delivered", GENEROUS,
                () -> "COMPLETED".equals(sagaState(email)) && delivered(email) == 3
                        && owed(email) == 0);
    }

    // ------------------------- (b) the outbox: a row committed and never sent is sent after all

    @Test
    void a_word_committed_but_never_sent_is_delivered_by_the_relay() throws Exception {
        String run = run();
        String email = "orphan-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        // the crash in the bad window: the saga finished and its verdict is a committed row, but
        // the process died before the first attempt — here, an outbox whose producer never started
        UUID sagaId = store.start(UUID.randomUUID(), email, idOf(email), Instant.now().minusSeconds(300));
        SagaOutbox dead = outboxOver(new SagaTopics(facts, Map.of(memesTopic, "memes")));
        dead.transactions().inTransaction(() -> {
            store.complete(sagaId, Instant.now());
            dead.announcer().announcePurged(sagaId, idOf(email), email, null);
            return null;
        });
        assertEquals("COMPLETED", sagaState(email));
        assertEquals(1, owed(email), "the seed must model the crash BEFORE anything was sent");

        // the restart: the relay finds the row it owes and sends it
        createTopics(facts, memesTopic, SagaTopics.OFFBOARDING_EVENTS);
        startLoop(store, facts, Map.of(memesTopic, "memes"), Duration.ofMillis(300),
                new SweepOverdue(store, Duration.ofMinutes(5)));

        JsonNode outcome = readMatching(SagaTopics.OFFBOARDING_EVENTS, Set.of(email), 1,
                GENEROUS, Duration.ZERO).getFirst();
        assertEquals("PORTAL_CONTENT_PURGED", outcome.path("type").asText(),
                "the relay must send the verdict the row holds, not invent another");
        awaitTrue("the row written down as delivered only after the broker had it", GENEROUS,
                () -> owed(email) == 0 && delivered(email) == 1);
    }

    // ------------------------------- (c) a poison pill drops, and its offset is gone for good

    @Test
    void a_poison_pill_is_dropped_and_a_restart_never_sees_it_again() throws Exception {
        String run = run();
        String poisonEmail = "poison-" + run + "@example.com";
        String emailA = "first-" + run + "@example.com";
        String emailB = "second-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        Map<String, String> participants = Map.of(memesTopic, "memes");
        createTopics(facts, memesTopic, SagaTopics.CONTENT_COMMANDS);
        KafkaLoop first = startLoop(store, facts, participants, Duration.ofHours(1),
                new SweepOverdue(store, Duration.ofMinutes(5)));

        // a fact whose id can never be a replay key, then a good one right behind it
        produce(facts, poisonEmail, "{\"id\":\"definitely-not-a-uuid\","
                + "\"type\":\"ACCOUNT_DELETION_REQUESTED\",\"email\":\"" + poisonEmail
                + "\",\"userId\":\"" + idOf(poisonEmail) + "\",\"version\":1}");
        produce(facts, emailA, deletionFact(UUID.randomUUID(), emailA, ""));

        readMatching(SagaTopics.CONTENT_COMMANDS, Set.of(emailA), 1, GENEROUS, Duration.ZERO);
        assertEquals(0, sagaCount(poisonEmail), "a dropped pill must open no saga");
        // the pill's offset must be COMMITTED, not merely skipped in memory
        awaitTrue("the committed offset moves past both records", GENEROUS,
                () -> committedOffset(facts) >= 2);

        stop(first);

        // the restart: same group, same topics — replays nothing, keeps processing
        startLoop(store, facts, participants, Duration.ofHours(1),
                new SweepOverdue(store, Duration.ofMinutes(5)));
        produce(facts, emailB, deletionFact(UUID.randomUUID(), emailB, ""));
        readMatching(SagaTopics.CONTENT_COMMANDS, Set.of(emailB), 1, GENEROUS, Duration.ZERO);

        List<JsonNode> allCommands = readMatching(SagaTopics.CONTENT_COMMANDS,
                Set.of(poisonEmail, emailA, emailB), 2, GENEROUS, Duration.ofSeconds(2));
        assertEquals(2, allCommands.size(),
                "exactly one command per good fact: the restart reprocessed neither the pill nor "
                        + "the already-committed fact");
    }

    // ------------------- (b2) the outbox stays truthful when the broker REJECTS the outcome

    /**
     * The one property the outbox library has to trust its host on — that the send reports
     * {@code confirmed()} only when the broker acknowledged — re-proven where the real producer is,
     * as memes and comments re-prove it for theirs. It used to be this loop's own promise: the
     * announced mark, earned only by a send whose future had been checked.
     */
    @Test
    void a_rejected_outcome_send_stays_owed_and_the_relay_delivers_it_after_repair()
            throws Exception {
        String run = run();
        String email = "toolarge-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        createTopics(facts, memesTopic, SagaTopics.CONTENT_COMMANDS, SagaTopics.OFFBOARDING_EVENTS);
        try {
            // choke the outcomes topic: max.message.bytes so small NOTHING fits, so every send
            // fails deterministically with RecordTooLargeException — a failure flush() never
            // reports, and only the producer's own completion callback (KafkaDispatch) sees.
            // INSIDE the try: if the alter's get() fails after the server applied it, the finally
            // still repairs the shared topic
            outcomesTopicMaxMessageBytes("1");
            startLoop(store, facts, Map.of(memesTopic, "memes"), Duration.ofMillis(300),
                    new SweepOverdue(store, Duration.ofMinutes(5)));

            produce(facts, email, deletionFact(UUID.randomUUID(), email, ""));
            JsonNode command = readMatching(SagaTopics.CONTENT_COMMANDS, Set.of(email), 1,
                    GENEROUS, Duration.ZERO).getFirst();
            UUID sagaId = UUID.fromString(command.path("sagaId").asText());
            produce(memesTopic, email, confirmation(email, sagaId));

            // the saga completes in the store, but its outcome bounces off the broker: its row
            // must stay owed, and no outcome may be readable on the topic
            awaitTrue("saga COMPLETED despite the choked outcomes topic", GENEROUS,
                    () -> "COMPLETED".equals(sagaState(email)));
            Thread.sleep(3_000);   // a first attempt and several relay passes, all refused
            assertEquals("COMPLETED", sagaState(email));
            assertEquals(1, owedOn(SagaTopics.OFFBOARDING_EVENTS, email),
                    "a verdict that never reached the broker must stay owed");
            assertEquals(0, readMatching(SagaTopics.OFFBOARDING_EVENTS, Set.of(email), 0,
                            Duration.ofSeconds(2), Duration.ofSeconds(2)).size(),
                    "no outcome can have landed on a topic that rejects every record");
        } finally {
            outcomesTopicMaxMessageBytes(null);   // the repair — and cleanup for the other tests
        }

        // with the limit restored the relay delivers the owed outcome, and only a REAL delivery
        // writes it down (the leash covers the row's grown backoff)
        JsonNode outcome = readMatching(SagaTopics.OFFBOARDING_EVENTS, Set.of(email), 1,
                Duration.ofSeconds(45), Duration.ZERO).getFirst();
        assertEquals("PORTAL_CONTENT_PURGED", outcome.path("type").asText());
        awaitTrue("the row settles only after the repair", Duration.ofSeconds(45),
                () -> owed(email) == 0);
    }

    // ------------- (b3) a retry is charged with its re-command, and the metric counts the charges

    /**
     * Until 2026-11-28 this case was "a dead broker burns no retries": the counter moved only once
     * the broker had accepted the re-command, so the sweeper could never capitulate without having
     * re-asked on the wire. The charge commits with the re-command's outbox row now — the command is
     * as good as sent — so what is left to pin here is that the two still go together and that the
     * metric counts exactly the charges the store took: every metered retry has its row, none is
     * metered twice, none into the void.
     */
    @Test
    void a_recommand_is_charged_with_its_row_and_the_metric_counts_exactly_the_charges()
            throws Exception {
        String run = run();
        String email = "retried-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        createTopics(facts, memesTopic, SagaTopics.CONTENT_COMMANDS, SagaTopics.OFFBOARDING_EVENTS);
        // a saga already long overdue when the loop wakes up — the sweeper's case from sweep one
        store.start(UUID.randomUUID(), email, idOf(email), Instant.now().minusSeconds(600));
        long meteredBefore = retriesDeliveredMetric();
        // a 2s purge timeout and one retry: the participant stays silent, so one re-command, one
        // charge, and the capitulation a timeout later
        startLoop(store, facts, Map.of(memesTopic, "memes"), Duration.ofMillis(300),
                new SweepOverdue(store, Duration.ofSeconds(2), 1, SweepOverdue.DEFAULT_RETENTION));

        readMatching(SagaTopics.CONTENT_COMMANDS, Set.of(email), 1, GENEROUS, Duration.ZERO);
        awaitTrue("the re-command's charge is in the store", GENEROUS, () -> retriesInDb(email) == 1);
        awaitTrue("with the retry spent and the silence persisting, the saga compensates",
                GENEROUS, () -> "COMPENSATED".equals(sagaState(email)));
        awaitTrue("the retries-delivered metric settles on the store's own count",
                Duration.ofSeconds(10),
                () -> retriesDeliveredMetric() - meteredBefore == retriesInDb(email));
    }

    /** The current offboarding_retries_delivered_total, read off the exposition text. */
    private long retriesDeliveredMetric() {
        for (String line : new MetricsEndpoint(observations).body().split("\n")) {
            if (line.startsWith("offboarding_retries_delivered_total ")) {
                return Long.parseLong(line.substring(line.lastIndexOf(' ') + 1).trim());
            }
        }
        throw new IllegalStateException("offboarding_retries_delivered_total not exposed");
    }

    /** SET a max.message.bytes override on the shared outcomes topic, or DELETE it (null). */
    private static void outcomesTopicMaxMessageBytes(String value) throws Exception {
        topicMaxMessageBytes(SagaTopics.OFFBOARDING_EVENTS, value);
    }

    /** SET a max.message.bytes override on a shared topic, or DELETE it (null). */
    private static void topicMaxMessageBytes(String topicName, String value) throws Exception {
        ConfigResource topic = new ConfigResource(ConfigResource.Type.TOPIC, topicName);
        AlterConfigOp op = value == null
                ? new AlterConfigOp(new ConfigEntry("max.message.bytes", ""), AlterConfigOp.OpType.DELETE)
                : new AlterConfigOp(new ConfigEntry("max.message.bytes", value), AlterConfigOp.OpType.SET);
        admin.incrementalAlterConfigs(Map.of(topic, List.of(op))).all().get(30, TimeUnit.SECONDS);
    }

    // --------------------------- (d) an infrastructure error: rewind, back off, process once

    @Test
    void an_infrastructure_outage_is_retried_until_the_record_lands_exactly_once() throws Exception {
        String run = run();
        String email = "outage-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        FailingFirstStore flaky = new FailingFirstStore(store, 2);
        createTopics(facts, memesTopic, SagaTopics.CONTENT_COMMANDS);
        KafkaLoop loop = startLoop(flaky, facts, Map.of(memesTopic, "memes"), Duration.ofHours(1),
                new SweepOverdue(flaky, Duration.ofMinutes(5)));

        produce(facts, email, deletionFact(UUID.randomUUID(), email, ""));

        // two failed passes back off 1s + 2s before the third succeeds — hence the long leash
        List<JsonNode> commands = readMatching(SagaTopics.CONTENT_COMMANDS, Set.of(email), 1,
                Duration.ofSeconds(45), Duration.ofSeconds(2));
        assertEquals(0, flaky.failuresLeft(), "the outage must actually have been exercised");
        // the guarantee is the final state, not the number of attempts: one saga, once
        assertEquals(1, sagaCount(email));
        assertEquals("STARTED", sagaState(email));
        assertEquals(1, commands.size(), "the rewound record must not double its command");
        assertTrue(loop.healthy(Duration.ofSeconds(60), Duration.ofHours(1)),
                "the loop must outlive the outage");
    }

    // ------------------------------------------------- (e) liveness: a stopped loop reports it

    @Test
    void a_stopped_loop_stalls_the_health_it_reports() throws Exception {
        String run = run();
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        createTopics(facts, memesTopic);
        KafkaLoop loop = startLoop(store, facts, Map.of(memesTopic, "memes"),
                Duration.ofMillis(200), new SweepOverdue(store, Duration.ofMinutes(5)));

        // one start per instance: a second start() would overwrite the producer and thread
        // fields under the running loops — the guard must refuse it outright
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> loop.start(KAFKA.getBootstrapServers()),
                "a second start() on the same instance must throw");

        // both loops must be genuinely PASSING, not just freshly initialised: after 3s of
        // life, the pass stamps have to be at most one poll/sweep old
        Thread.sleep(3_000);
        assertTrue(loop.healthy(Duration.ofSeconds(2), Duration.ofSeconds(2)),
                "a running loop completes passes well inside two seconds");

        stop(loop);
        Thread.sleep(1_000);
        assertFalse(loop.healthy(Duration.ofMillis(500), Duration.ofHours(1)),
                "a stopped consumer loop must read as stalled");
        assertFalse(loop.healthy(Duration.ofHours(1), Duration.ofMillis(500)),
                "a stopped sweeper loop must read as stalled");
    }

    // --------------- (f) readiness vs liveness: a permanent outage is UNREADY, never DEAD

    @Test
    void a_permanently_failing_pass_stalls_readiness_while_the_liveness_heartbeat_keeps_beating()
            throws Exception {
        String run = run();
        String email = "wedged-" + run + "@example.com";
        String facts = "security-events-" + run;
        String memesTopic = "memes-events-" + run;
        createTopics(facts, memesTopic, SagaTopics.CONTENT_COMMANDS);
        // a store that never recovers: every consumer pass over the fact fails and backs off —
        // the situation where /health must scream 503 while /alive must NOT invite a restart
        // (bouncing the process would not fix the store)
        FailingFirstStore broken = new FailingFirstStore(store, Integer.MAX_VALUE);
        KafkaLoop loop = startLoop(broken, facts, Map.of(memesTopic, "memes"),
                Duration.ofMillis(300), new SweepOverdue(broken, Duration.ofMinutes(5)));
        produce(facts, email, deletionFact(UUID.randomUUID(), email, ""));

        // the fact arrives within a poll; from then on every pass fails, backing off 1s, 2s, 4s —
        // after six seconds the last COMPLETED pass is several seconds old, the heartbeats are not
        Thread.sleep(6_000);
        assertFalse(loop.healthy(Duration.ofSeconds(2), Duration.ofHours(1)),
                "readiness: no consumer pass completes over a permanently failing store");
        assertTrue(loop.alive(Duration.ofSeconds(30)),
                "liveness: failing iterations must keep the heartbeat — the thread IS scheduling");

        stop(loop);
        assertFalse(loop.alive(Duration.ofHours(1)),
                "a dead loop thread reads dead immediately, no stall tolerance to wait out");
    }

    // ------- (g) /alive vs delivery.timeout: a broker outage must never read as a dead thread

    @Test
    void a_broker_outage_keeps_the_liveness_beat_inside_the_producer_clock_rhythm()
            throws Exception {
        String run = run();
        String email = "deadair-alive-" + run + "@example.com";
        // an overdue saga: every sweep re-commands it, so the sweeper actually SENDS into the
        // dead air — the exact iteration a default-config producer would hold for max.block 60s
        // / delivery.timeout 120s, outlasting the /alive tolerance and faking a dead thread
        store.start(UUID.randomUUID(), email, idOf(email), Instant.now().minusSeconds(600));

        // nothing listens on port 1; the test seam shrinks the delivery clocks (2s instead of
        // the production 30s) so the proof runs in seconds while keeping the same shape:
        // clocks bounded well inside the observed tolerance
        Duration deliveryTimeout = Duration.ofSeconds(2);
        String facts = "security-events-" + run;
        SagaTopics topics = new SagaTopics(facts, Map.of());
        SagaOutbox outbox = outboxOver(topics);
        // a purge timeout of a millisecond and a budget nobody exhausts: every tick finds the case
        // overdue again and re-commands it, so every sweep hands a send to the dead air
        EventsRouter router = Main.router(store, Set.of(),
                new SweepOverdue(store, Duration.ofMillis(1), 1_000, SweepOverdue.DEFAULT_RETENTION),
                outbox, Clock.systemUTC(), MAPPER, Observations.<Observation>silent());
        KafkaLoop loop = new KafkaLoop(router, topics, Duration.ofMillis(200), outbox,
                deliveryTimeout, Duration.ofSeconds(1), deliveryTimeout, Duration.ofSeconds(1),
                Observations.<Observation>silent());
        loop.start("localhost:1");
        loops.add(loop);

        // through 11s of outage the beat never ages past sweep + max.block (0.2 + 2s) — a 10s leash
        // the UNBOUNDED producer could not survive, its first blocked send alone holding the
        // iteration for 60s
        long observeUntil = System.currentTimeMillis() + 11_000;
        while (System.currentTimeMillis() < observeUntil) {
            assertTrue(loop.alive(Duration.ofSeconds(10)),
                    "a broker outage must never stall the liveness beat: /alive restarting the"
                            + " pod would not fix the broker");
            Thread.sleep(250);
        }
        // readiness is allowed — expected, even — to scream through the same outage. It is the
        // consumer's probe that says so now: the sweeper's pass is the database's, and it completes
        // — what it said waits in the outbox — where it used to fail on its own undelivered sends
        assertFalse(loop.healthy(Duration.ofSeconds(3), Duration.ofHours(1)),
                "the consumer gets no answer from dead air, so /health reports it");
    }

    // ------ (h) /health vs SILENCE: a quiet instance must not mistake dead air for good health

    @Test
    void a_dead_broker_on_a_quiet_topic_fails_the_probe_and_stalls_readiness_not_liveness()
            throws Exception {
        String run = run();
        String facts = "security-events-" + run;
        // nothing listens on port 1, and nothing is produced: every poll comes back empty and
        // commitSync() with nothing consumed is a no-op, so before the honesty probe this loop
        // stamped a COMPLETED pass every second — /health answered 200 straight through an
        // outage it promises to report (the same lie collections' quiet topic used to tell).
        // The sweeper sleeps an hour, so the verdict below is the consumer's alone
        SagaTopics topics = new SagaTopics(facts, Map.of());
        SagaOutbox outbox = outboxOver(topics);
        EventsRouter router = Main.router(store, Set.of(), new SweepOverdue(store, Duration.ofMinutes(5)),
                outbox, Clock.systemUTC(), MAPPER, Observations.<Observation>silent());
        KafkaLoop loop = new KafkaLoop(router, topics, Duration.ofHours(1), outbox,
                Duration.ofSeconds(2), Duration.ofSeconds(1), Duration.ofSeconds(2),
                Duration.ofSeconds(1),   // the seam: 1s of probe patience instead of 5
                Observations.<Observation>silent());
        loop.start("localhost:1");
        loops.add(loop);

        // the first iteration probes, so the pass marker freezes at once: within the probe's
        // patience plus the tolerance asserted here, /health has to be reporting the outage
        awaitTrue("readiness to stall once the probe finds no broker", Duration.ofSeconds(20),
                () -> !loop.healthy(Duration.ofSeconds(3), Duration.ofHours(1)));
        // through the failing probes and their growing backoff the beat keeps beating: the
        // silence freezes readiness ONLY, it never asks for a rewind and never wedges a thread
        long observeUntil = System.currentTimeMillis() + 8_000;
        while (System.currentTimeMillis() < observeUntil) {
            assertTrue(loop.alive(Duration.ofSeconds(30)),
                    "liveness must stay green through it: the thread keeps iterating, and"
                            + " restarting the pod would not bring the broker back");
            assertFalse(loop.healthy(Duration.ofSeconds(3), Duration.ofHours(1)),
                    "and readiness must stay 503 for as long as the broker keeps silent");
            Thread.sleep(250);
        }
    }

    // ------ (i) the sweeper's own trace: what it sends must be greppable, especially on failure

    @Test
    void a_recommand_from_the_sweeper_carries_a_correlation_id_minted_from_its_saga()
            throws Exception {
        String run = run();
        String email = "sweepcid-" + run + "@example.com";
        String facts = "security-events-" + run;
        createTopics(facts, SagaTopics.CONTENT_COMMANDS);
        // an already-overdue saga, so the first sweep re-commands it. This is the path that used to
        // go out bare: the consumer propagates the cid of the record it handles, the sweeper had
        // none to propagate and sent nothing — so a re-command and a capitulation were
        // untraceable exactly when an operator is looking for them
        // start() takes the FACT id and hands back the saga's own id — the one the header names
        UUID sagaId = store.start(UUID.randomUUID(), email, idOf(email), Instant.now().minusSeconds(600));

        startLoop(store, facts, Map.of(), Duration.ofMillis(300),
                new SweepOverdue(store, Duration.ofMinutes(5)));

        ConsumerRecord<String, String> recommand = readMatchingRecords(
                SagaTopics.CONTENT_COMMANDS, Set.of(email), 1, GENEROUS, Duration.ZERO).getFirst();

        String cid = cidHeader(recommand);
        assertNotNull(cid, "a sweeper re-command must carry " + KafkaLoop.CID_HEADER
                + ": without it the trace dies on the failure path");
        assertEquals("saga-" + sagaId.toString().substring(0, 8), cid,
                "the id names the SAGA, so everything said about one case shares it and no address"
                        + " leaks into the header");
        assertFalse(cid.contains(email), "the correlation id must never carry personal data");
    }

    // ---------------------------------------------------------------------------- the wiring

    /** The correlation id of a record, or null — headers are bytes, and absence is meaningful. */
    private static String cidHeader(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(KafkaLoop.CID_HEADER);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    /** The chain Main runs — router, outbox, relay — over {@code sagaStore}, started on the broker. */
    private KafkaLoop startLoop(SagaStore sagaStore, String factsTopic,
                                Map<String, String> participantByTopic, Duration sweepEvery,
                                SweepOverdue sweep) {
        SagaTopics topics = new SagaTopics(factsTopic, participantByTopic);
        SagaOutbox outbox = outboxOver(topics);
        EventsRouter router = Main.router(sagaStore, Set.copyOf(participantByTopic.values()), sweep,
                outbox, Clock.systemUTC(), MAPPER, observations);
        KafkaLoop loop = new KafkaLoop(router, topics, sweepEvery, outbox, observations);
        loop.start(KAFKA.getBootstrapServers());
        loops.add(loop);
        return loop;
    }

    /** The saga's outbox on this test's database, with the quick relay. */
    private SagaOutbox outboxOver(SagaTopics topics) {
        return new SagaOutbox(dataSource, engine, topics, MAPPER, Clock.systemUTC(), QUICK_RELAY);
    }

    private void stop(KafkaLoop loop) {
        loop.shutdown();
        loops.remove(loop);
    }

    /** A short unique tag: per-test topics and emails, so the shared topics stay readable. */
    private static String run() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static void createTopics(String... names) throws Exception {
        List<NewTopic> topics = new ArrayList<>();
        for (String name : names) {
            topics.add(new NewTopic(name, 1, (short) 1));
        }
        for (Map.Entry<String, KafkaFuture<Void>> creation
                : admin.createTopics(topics).values().entrySet()) {
            try {
                creation.getValue().get(30, TimeUnit.SECONDS);
            } catch (ExecutionException existsMaybe) {
                if (!(existsMaybe.getCause() instanceof TopicExistsException)) {
                    throw existsMaybe;
                }
            }
        }
    }

    private static void produce(String topic, String key, String value) throws Exception {
        testProducer.send(new ProducerRecord<>(topic, key, value)).get(10, TimeUnit.SECONDS);
    }

    /** The id security minted for an address: the test speaks in addresses, the saga in ids. */
    private static UUID idOf(String email) {
        return UUID.nameUUIDFromBytes(("user:" + email).getBytes(StandardCharsets.UTF_8));
    }

    private static String deletionFact(UUID factId, String email, String extraJson) {
        return "{\"id\":\"" + factId + "\",\"type\":\"ACCOUNT_DELETION_REQUESTED\",\"email\":\""
                + email + "\",\"userId\":\"" + idOf(email) + "\",\"version\":1" + extraJson + "}";
    }

    private static String confirmation(String email, UUID sagaId) {
        return "{\"id\":\"" + UUID.randomUUID() + "\",\"type\":\"USER_CONTENT_PURGED\",\"userId\":\""
                + idOf(email) + "\",\"sagaId\":\"" + sagaId + "\",\"version\":1}";
    }

    /**
     * Read a topic from the beginning with a throwaway group and keep the records whose email is
     * one of ours (the command/outcome topics are shared across tests). Waits until {@code atLeast}
     * matches arrived; a non-zero {@code settle} then keeps listening for stragglers — that is how
     * the exact-count assertions catch a duplicate that should not exist.
     */
    private static List<JsonNode> readMatching(String topic, Set<String> emails, int atLeast,
                                               Duration timeout, Duration settle) throws Exception {
        List<JsonNode> events = new ArrayList<>();
        for (ConsumerRecord<String, String> record
                : readMatchingRecords(topic, emails, atLeast, timeout, settle)) {
            events.add(MAPPER.readTree(record.value()));
        }
        return events;
    }

    /**
     * The same read, but handing back the RECORDS — the only way to assert on headers (the
     * correlation id rides there, not in the payload).
     */
    private static List<ConsumerRecord<String, String>> readMatchingRecords(
            String topic, Set<String> emails, int atLeast, Duration timeout, Duration settle)
            throws Exception {
        Properties props = new Properties();
        props.put("bootstrap.servers", KAFKA.getBootstrapServers());
        props.put("group.id", "probe-" + UUID.randomUUID());
        props.put("enable.auto.commit", "false");
        props.put("auto.offset.reset", "earliest");
        props.put("key.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
        props.put("value.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
        List<ConsumerRecord<String, String>> matches = new ArrayList<>();
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        try (KafkaConsumer<String, String> probe = new KafkaConsumer<>(props)) {
            List<TopicPartition> partitions = probe.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition()))
                    .toList();
            probe.assign(partitions);
            probe.seekToBeginning(partitions);
            long settledAt = Long.MAX_VALUE;
            while (System.currentTimeMillis() < deadline
                    && System.currentTimeMillis() < settledAt) {
                for (ConsumerRecord<String, String> record : probe.poll(Duration.ofMillis(200))) {
                    JsonNode event = MAPPER.readTree(record.value());
                    // a command names the leaver by id, an outcome by address: match either
                    if (emails.contains(event.path("email").asText())
                            || emails.stream().anyMatch(e -> idOf(e).toString().equals(event.path("userId").asText()))) {
                        matches.add(record);
                        settledAt = Long.MAX_VALUE;   // a new match restarts the settle window
                    }
                }
                if (matches.size() >= atLeast && settledAt == Long.MAX_VALUE) {
                    if (settle.isZero()) {
                        return matches;
                    }
                    settledAt = System.currentTimeMillis() + settle.toMillis();
                }
            }
        }
        if (matches.size() < atLeast) {
            fail("expected at least " + atLeast + " record(s) for " + emails + " on " + topic
                    + " within " + timeout + " but saw " + matches.size() + ": " + matches);
        }
        return matches;
    }

    /** The loop group's committed offset on the (single-partition) topic; -1 while none. */
    private static long committedOffset(String topic) {
        try {
            Map<TopicPartition, OffsetAndMetadata> committed = admin
                    .listConsumerGroupOffsets(LOOP_GROUP)
                    .partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS);
            OffsetAndMetadata offset = committed.get(new TopicPartition(topic, 0));
            return offset == null ? -1 : offset.offset();
        } catch (Exception unavailable) {
            return -1;
        }
    }

    private static void awaitTrue(String what, Duration timeout, BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        fail("gave up waiting for: " + what);
    }

    // ------------------------------------------------------------------ the store's state, raw

    private String sagaState(String email) {
        return querySaga(email, "state").orElse(null);
    }

    /** Outbox rows about this person — keyed by their id — still owed. */
    private int owed(String email) {
        return outboxCount(email, null, "published_at IS NULL");
    }

    /** The same, on one topic only. */
    private int owedOn(String topic, String email) {
        return outboxCount(email, topic, "published_at IS NULL");
    }

    /** Outbox rows about this person the broker acknowledged and the relay wrote down. */
    private int delivered(String email) {
        return outboxCount(email, null, "published_at IS NOT NULL");
    }

    private int outboxCount(String email, String topic, String condition) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM offboarding_outbox WHERE event_key IN (?, ?) AND "
                             + condition + (topic == null ? "" : " AND topic = ?"))) {
            statement.setString(1, email);
            statement.setString(2, idOf(email).toString());
            if (topic != null) {
                statement.setString(3, topic);
            }
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int retriesInDb(String email) {
        return querySaga(email, "retries").map(Integer::parseInt).orElse(-1);
    }

    private int sagaCount(String email) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM offboarding_sagas WHERE email = ?")) {
            statement.setString(1, email);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Optional<String> querySaga(String email, String column) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT " + column + " FROM offboarding_sagas WHERE email = ?")) {
            statement.setString(1, email);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.ofNullable(result.getString(1)) : Optional.empty();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The simulated infrastructure outage: the first {@code failures} calls to {@link #start}
     * throw — the loop must rewind, back off and retry until the store recovers, and the
     * idempotent transitions must keep the retries invisible in the final state.
     */
    private static final class FailingFirstStore implements SagaStore {
        private final SagaStore inner;
        private final AtomicInteger failures;

        FailingFirstStore(SagaStore inner, int failures) {
            this.inner = inner;
            this.failures = new AtomicInteger(failures);
        }

        int failuresLeft() {
            return Math.max(0, failures.get());
        }

        @Override
        public UUID start(Opening opening, Instant at) {
            if (failures.get() > 0) {
                failures.decrementAndGet();
                throw new IllegalStateException("simulated database outage");
            }
            return inner.start(opening, at);
        }

        @Override
        public java.util.Optional<Recorded> confirm(UUID userId, UUID sagaId, String participant,
                                                    Set<String> required, Instant at) {
            return inner.confirm(userId, sagaId, participant, required, at);
        }

        @Override
        public boolean complete(UUID sagaId, Instant at) {
            return inner.complete(sagaId, at);
        }

        @Override
        public java.util.Optional<Decided> decide(UUID sagaId, AccountFate fate, Instant at) {
            return inner.decide(sagaId, fate, at);
        }

        @Override
        public java.util.Optional<Decided> decided(UUID sagaId) {
            return inner.decided(sagaId);
        }

        @Override
        public SweepResult sweepOverdue(Instant cutoff, int maxRetries, Instant at, Unasked unasked) {
            return inner.sweepOverdue(cutoff, maxRetries, at, unasked);
        }

        @Override
        public boolean retryDelivered(UUID sagaId, int retriesSoFar, Instant at) {
            return inner.retryDelivered(sagaId, retriesSoFar, at);
        }

        @Override
        public int deleteFinishedBefore(Instant olderThan) {
            return inner.deleteFinishedBefore(olderThan);
        }
    }
}
