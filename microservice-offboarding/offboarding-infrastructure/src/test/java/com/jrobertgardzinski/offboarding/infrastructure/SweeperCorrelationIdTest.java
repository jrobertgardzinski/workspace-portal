package com.jrobertgardzinski.offboarding.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.offboarding.application.EventsRouter;
import com.jrobertgardzinski.offboarding.domain.Observation;
import com.jrobertgardzinski.offboarding.domain.Opening;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.jdbc.JdbcTransactions;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Everything the sweeper says carries a correlation id — including the commands that announce
 * nothing and charge no retry. The re-command has its own guard against a real broker
 * ({@code KafkaLoopIntegrationTest}); this is about the ones that used to travel bare, on exactly
 * the failure paths an operator follows an id through.
 *
 * <p>Read off the outbox rows the real sweep writes, through the chain Main assembles: the id is
 * stamped when the word is said and stored with it, so the row is where it is decided.
 */
@Epic("Infrastructure")
@Feature("Correlation id")
class SweeperCorrelationIdTest {

    private static final String LEAVER = "alice@example.com";
    private static final Instant T0 = Instant.parse("2026-07-11T12:00:00Z");

    private final DataSource pool = Database.migratedDataSource();

    @BeforeEach
    void cleanSlate() throws Exception {
        try (Connection connection = pool.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM offboarding_outbox");
            statement.executeUpdate("DELETE FROM offboarding_confirmations");
            statement.executeUpdate("DELETE FROM offboarding_saga_facts");
            statement.executeUpdate("DELETE FROM offboarding_sagas");
        }
    }

    @Test
    void the_compensation_command_carries_the_same_saga_id_as_the_verdict_it_rides_with()
            throws Exception {
        // THE finding this pins. The loop's first minted id was read off the outcome and the
        // retry — both absent from every participant COMMAND the sweeper sends. So the
        // PORTAL_PURGE_FAILED went out with saga-xxxxxxxx while the RESTORE_USER_CONTENT that is
        // supposed to give the leaver's content back went out with no trace at all: an operator
        // following the verdict's id sees the participants' restore logs and nothing linking the
        // command that caused them — and if the restore is what went missing, the one hop that
        // would prove it was sent has no id
        JdbcTransactions engine = new JdbcTransactions(pool);
        JdbcSagaStore store = new JdbcSagaStore(engine.dataSource());
        SagaOutbox outbox = new SagaOutbox(pool, engine,
                new SagaTopics("security-events", Map.of("memes-events", "memes")),
                new ObjectMapper(), Clock.systemUTC());
        UUID saga = store.start(new Opening(UUID.randomUUID(), LEAVER, null, null, Set.of("memes")), T0);
        Clock later = Clock.fixed(T0.plusSeconds(600), ZoneOffset.UTC);
        EventsRouter router = Main.router(store, Set.of("memes"),
                new SweepOverdue(store, Duration.ofSeconds(120), 0, SweepOverdue.DEFAULT_RETENTION),
                outbox, later, new ObjectMapper(), Observations.<Observation>silent());

        router.sweepOverdue();   // no retries left: this one sweep capitulates

        Map<String, String> cidByType = cidByType();
        String expected = "saga-" + saga.toString().substring(0, 8);
        assertNotNull(cidByType.get("RESTORE_USER_CONTENT"),
                "the compensation command must carry a correlation id — it is half of the story"
                        + " the failure verdict tells: " + cidByType);
        assertEquals(expected, cidByType.get("RESTORE_USER_CONTENT"),
                "and it must be the id of the saga it belongs to");
        assertEquals(cidByType.get("PORTAL_PURGE_FAILED"), cidByType.get("RESTORE_USER_CONTENT"),
                "the two went out in one breath and must be followable as one conversation");
    }

    private Map<String, String> cidByType() throws Exception {
        Map<String, String> cids = new LinkedHashMap<>();
        try (Connection connection = pool.getConnection();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT event_type, cid FROM offboarding_outbox");
             ResultSet rows = select.executeQuery()) {
            while (rows.next()) {
                cids.put(rows.getString(1), rows.getString(2));
            }
        }
        return cids;
    }
}
