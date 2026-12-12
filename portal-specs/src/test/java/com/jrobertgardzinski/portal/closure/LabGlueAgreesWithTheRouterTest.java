package com.jrobertgardzinski.portal.closure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.offboarding.application.EventsRouter;
import com.jrobertgardzinski.offboarding.application.Source;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.portal.lab.design.OffboardingGlue;
import com.jrobertgardzinski.portal.lab.world.Message;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The laboratory replaces {@link EventsRouter} — which lives in offboarding-application, above the
 * line the lab may not cross, and speaks JSON, which the lab may not — with its own glue
 * ({@link OffboardingGlue}, in portal-lab's test-jar). Whatever the lab finds about design B is only
 * as good as that replacement, so here both are handed the same arrivals, each with offboarding's
 * real scenarios on fakes of its own, and must leave the same cases behind and have said the same
 * things (PLAN-LABORATORIUM.md §6, stage 2).
 *
 * <p>What a record cannot carry is left out, and is the lab's known blind spot: a field present
 * as JSON null or of the wrong JSON type, a policy that is not an object, a payload that is not
 * JSON, a type nobody knows. The sweep is stage 5's and is not compared here.
 */
class LabGlueAgreesWithTheRouterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T12:00:00Z"), ZoneOffset.UTC);
    private static final Set<String> PARTICIPANTS = Set.of("memes", "comments", "collections");

    private static final String FACT = "6bddd4ec-eeee-3296-98ac-e7836e30789c";
    private static final String SECURITY_SAGA = "3aab4999-2d76-3495-b631-a92b2bfe9f18";
    private static final String LEAVER = "9abdf068-0af7-47c2-b7fe-92b68aeb18e2";
    private static final String EMAIL = "leaver@example.com";
    /** Stands for the case the first fact opened: its id is random, and each side has its own. */
    private static final String THE_CASE = "<the case>";
    private static final String SECURITY = "security";

    /** One arrival: who the topic says sent it, and the record's fields, type included. */
    record Arrival(String source, Map<String, Object> fields) {

        Arrival without(String field) {
            Map<String, Object> fewer = new LinkedHashMap<>(fields);
            fewer.remove(field);
            return new Arrival(source, fewer);
        }

        Arrival with(String field, Object value) {
            Map<String, Object> more = new LinkedHashMap<>(fields);
            more.put(field, value);
            return new Arrival(source, more);
        }

        Arrival from(String otherSource) {
            return new Arrival(otherSource, fields);
        }
    }

    static Arrival fact() {
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("id", FACT);
        fact.put("sagaId", SECURITY_SAGA);
        fact.put("type", ClosureMessages.ACCOUNT_DELETION_REQUESTED);
        fact.put("email", EMAIL);
        fact.put("initiatedBy", "SELF");
        fact.put("version", 1);
        fact.put("userId", LEAVER);
        return new Arrival(SECURITY, fact);
    }

    static Arrival confirmationFrom(String participant) {
        Map<String, Object> confirmation = new LinkedHashMap<>();
        confirmation.put("type", ClosureMessages.USER_CONTENT_PURGED);
        confirmation.put("sagaId", THE_CASE);
        confirmation.put("userId", LEAVER);
        confirmation.put("reserved", 2);
        return new Arrival(participant, confirmation);
    }

    static Stream<Arguments> stories() {
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("memes", "KEEP_POPULAR_ANONYMIZED:3");
        Map<String, Object> tooMuch = new LinkedHashMap<>();
        tooMuch.put("memes", "x".repeat(9000));
        return Stream.of(
                story("a fact opens a case and commands the mark", fact()),
                story("the same fact twice opens one case", fact(), fact()),
                story("a fact without an id is dropped", fact().without("id")),
                story("a fact with a mangled id is dropped", fact().with("id", "not-an-id")),
                story("a fact with a blank address is dropped", fact().with("email", " ")),
                story("a fact without an address is dropped", fact().without("email")),
                story("a fact without identity's saga still opens a case", fact().without("sagaId")),
                story("a fact with an empty saga id is dropped", fact().with("sagaId", "")),
                story("a fact with a mangled saga id is dropped", fact().with("sagaId", "nope")),
                story("a fact without a user id opens nothing", fact().without("userId")),
                story("a fact with a mangled user id opens nothing", fact().with("userId", "nope")),
                story("an administrator's conditions ride the case",
                        fact().with("initiatedBy", "ADMIN").with("policy", conditions)),
                story("conditions over 8 KiB are dropped and the case opens without them",
                        fact().with("initiatedBy", "ADMIN").with("policy", tooMuch)),
                story("an initiator nobody knows reads as the owner", fact().with("initiatedBy", "ROOT")),
                story("a missing initiator reads as the owner", fact().without("initiatedBy")),
                story("a fact on a participant's topic is not a fact", fact().from("memes")),
                story("a confirmation on security's topic is not a confirmation",
                        fact(), confirmationFrom(SECURITY)),
                story("three confirmations complete the case and command the erasure",
                        fact(), confirmationFrom("memes"), confirmationFrom("comments"), confirmationFrom("collections")),
                story("a confirmation said twice counts once",
                        fact(), confirmationFrom("memes"), confirmationFrom("memes")),
                story("a confirmation after the case completed changes nothing",
                        fact(), confirmationFrom("memes"), confirmationFrom("comments"),
                        confirmationFrom("collections"), confirmationFrom("comments")),
                story("a confirmation without the case's id is placed by the leaver",
                        fact(), confirmationFrom("memes").without("sagaId")),
                story("a confirmation with a mangled case id is dropped",
                        fact(), confirmationFrom("memes").with("sagaId", "nope")),
                story("a confirmation without a user id is dropped",
                        fact(), confirmationFrom("memes").without("userId")),
                story("a confirmation with no case to land in is a stray", confirmationFrom("memes")),
                story("a confirmation from somebody the case does not wait for",
                        fact(), confirmationFrom("strangers")));
    }

    private static Arguments story(String name, Arrival... arrivals) {
        return Arguments.of(name, List.of(arrivals));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("stories")
    void the_glue_does_what_the_router_does(String name, List<Arrival> arrivals) throws Exception {
        Side routed = new Side();
        EventsRouter router = new EventsRouter(routed.open, routed.record,
                new SweepOverdueSagas(new SweepOverdue(routed.sagas, Duration.ofMinutes(2)), routed.announcer, CLOCK),
                routed.runner, MAPPER);
        Side glued = new Side();
        OffboardingGlue glue = new OffboardingGlue(glued.open, glued.record, glued.runner);

        for (Arrival arrival : arrivals) {
            Map<String, Object> forRouter = routed.placed(arrival.fields());
            router.handle(SECURITY.equals(arrival.source()) ? Source.SECURITY : Source.participant(arrival.source()),
                    MAPPER.writeValueAsString(forRouter));
            glue.handle(arrival.source(), asRecord(glued.placed(arrival.fields())));
        }

        assertEquals(routed.state(), glued.state());
    }

    /** The same fields as the record the lab's wire carries. */
    private static Message asRecord(Map<String, Object> fields) throws Exception {
        String type = String.valueOf(fields.get("type"));
        if (ClosureMessages.ACCOUNT_DELETION_REQUESTED.equals(type)) {
            Object policy = fields.get("policy");
            return new Message.AccountDeletionRequested(text(fields.get("id")), text(fields.get("sagaId")),
                    text(fields.get("email")), text(fields.get("userId")), text(fields.get("initiatedBy")),
                    policy == null ? null : MAPPER.writeValueAsString(policy));
        }
        if (ClosureMessages.USER_CONTENT_PURGED.equals(type)) {
            return new Message.Confirmation(text(fields.get("sagaId")), text(fields.get("userId")),
                    ((Number) fields.get("reserved")).intValue());
        }
        throw new IllegalArgumentException("no record for " + type);
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    /** Offboarding's scenarios on fakes of their own, with an announcer that writes down what it was told to say. */
    private static final class Side {

        final FakeTransactions database = new FakeTransactions();
        final FakeSagaStore sagas = new FakeSagaStore(database);
        final List<String> said = new ArrayList<>();
        final Map<UUID, String> caseNames = new LinkedHashMap<>();
        final SagaAnnouncer announcer = new SagaAnnouncer() {
            @Override
            public void commandMark(UUID sagaId, UUID userId, String policy, String initiatedBy) {
                said.add("commandMark " + name(sagaId) + " " + userId + " " + policy + " " + initiatedBy);
            }

            @Override
            public void commandErase(UUID sagaId, UUID userId, String policy, String initiatedBy) {
                said.add("commandErase " + name(sagaId) + " " + userId + " " + policy + " " + initiatedBy);
            }

            @Override
            public void commandRestore(UUID sagaId, UUID userId) {
                said.add("commandRestore " + name(sagaId) + " " + userId);
            }

            @Override
            public void announcePurged(UUID sagaId, UUID userId, String email, UUID securitySagaId) {
                said.add("announcePurged " + name(sagaId) + " " + userId + " " + email + " " + securitySagaId);
            }

            @Override
            public void announcePurgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                                            Set<String> confirmed) {
                said.add("announcePurgeFailed " + name(sagaId) + " " + userId + " " + email + " "
                        + securitySagaId + " " + new TreeSet<>(confirmed));
            }

            @Override
            public boolean markStillWaiting(UUID sagaId, UUID userId) {
                return false;
            }
        };
        final OpenOffboarding open = new OpenOffboarding(new BeginOffboarding(sagas, PARTICIPANTS), announcer, CLOCK);
        final RecordPurgeConfirmation record =
                new RecordPurgeConfirmation(new RecordConfirmation(sagas, PARTICIPANTS), announcer, CLOCK);
        final OrchestrationRunner runner = new OrchestrationRunner(database);

        /** The arrival with this side's own case id where the story says "the case". */
        Map<String, Object> placed(Map<String, Object> fields) {
            Map<String, Object> placed = new LinkedHashMap<>(fields);
            if (THE_CASE.equals(placed.get("sagaId"))) {
                placed.put("sagaId", sagas.all().isEmpty() ? UUID.nameUUIDFromBytes(new byte[0]).toString()
                        : sagas.all().getFirst().id.toString());
            }
            return placed;
        }

        /** Every case and everything said, with the random case ids replaced by their order of appearance. */
        String state() {
            List<String> cases = sagas.all().stream().map(saga -> String.join(" | ",
                    name(saga.id), saga.state, saga.email, String.valueOf(saga.userId),
                    String.valueOf(saga.factId), String.valueOf(saga.securitySagaId),
                    String.valueOf(saga.initiatedBy), String.valueOf(saga.policy),
                    new TreeSet<>(saga.confirmed).toString(), String.valueOf(saga.retries))).toList();
            return String.join("\n", cases) + "\n---\n" + String.join("\n", said);
        }

        private String name(UUID sagaId) {
            return caseNames.computeIfAbsent(sagaId, id -> "case " + (caseNames.size() + 1));
        }
    }
}
