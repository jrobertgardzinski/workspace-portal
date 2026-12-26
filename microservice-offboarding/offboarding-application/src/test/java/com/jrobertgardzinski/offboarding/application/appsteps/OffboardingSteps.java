package com.jrobertgardzinski.offboarding.application.appsteps;

import com.jrobertgardzinski.offboarding.application.RecordingRouter;
import com.jrobertgardzinski.offboarding.application.Routers;
import com.jrobertgardzinski.offboarding.application.Destination;
import com.jrobertgardzinski.offboarding.application.SagaMessage;
import com.jrobertgardzinski.offboarding.application.SagaMessages;
import com.jrobertgardzinski.offboarding.application.Source;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import io.cucumber.java.Before;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scenarios drive the REAL router — the same code the Kafka loop calls — with the in-memory
 * store and a hand-wound clock; what the case says, spelt by the real {@link SagaMessages}, is
 * what the portal would publish.
 */
public class OffboardingSteps {

    private static final String FACTS_TOPIC = "security-events";
    private static final Duration TIMEOUT = Duration.ofMinutes(2);

    private final ObjectMapper mapper = new ObjectMapper();
    private FakeSagaStore store;
    private RecordingRouter router;
    private Instant now;
    private final List<SagaMessage> announced = new ArrayList<>();

    @Before
    public void wire() {
        now = Instant.parse("2026-07-11T12:00:00Z");
        store = new FakeSagaStore();
        withParticipants(Map.of(
                "memes-events", "memes",
                "comments-events", "comments",
                "usercollections-events", "collections"));
    }

    private void withParticipants(Map<String, String> participantByTopic) {
        // the map is still keyed by topic because the SCENARIOS name participants that way; the
        // router never sees it — it hears a Source and answers a Destination
        Set<String> participants = Set.copyOf(participantByTopic.values());
        router = Routers.recording(
                new BeginOffboarding(store, participants),
                new RecordConfirmation(store, participants),
                new DecideByAccountFate(store),
                new SweepOverdue(store, TIMEOUT),
                mapper, tickingClock());
    }

    /** A clock the steps advance by reassigning {@link #now}. */
    private Clock tickingClock() {
        return new Clock() {
            @Override
            public Instant instant() {
                return now;
            }

            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }
        };
    }

    @Given("the portal has no content participants configured")
    public void noParticipants() {
        withParticipants(Map.of());
    }

    @Given("security announced that {word} requested deletion")
    @When("security announces that {word} requested deletion")
    public void deletionRequested(String email) {
        announced.addAll(router.handle(Source.SECURITY,
                "{\"id\":\"" + factId(email) + "\",\"type\":\"ACCOUNT_DELETION_REQUESTED\","
                        + "\"email\":\"" + email + "\",\"userId\":\"" + idOf(email) + "\",\"version\":1}"));
    }

    @Given("security announced that {word} requested deletion choosing memes={word} and comments={word}")
    @When("security announces that {word} requested deletion choosing memes={word} and comments={word}")
    public void deletionRequestedWithPolicy(String email, String memesRule, String commentsRule) {
        announced.addAll(router.handle(Source.SECURITY,
                "{\"id\":\"" + factId(email) + "\",\"type\":\"ACCOUNT_DELETION_REQUESTED\","
                        + "\"email\":\"" + email + "\",\"userId\":\"" + idOf(email) + "\","
                        + "\"policy\":{\"memes\":\"" + memesRule + "\",\"comments\":\"" + commentsRule + "\"},"
                        + "\"version\":1}"));
    }

    private static java.util.UUID factId(String email) {
        return java.util.UUID.nameUUIDFromBytes(("fact:" + email).getBytes());
    }

    private static String idOf(String email) {
        return com.jrobertgardzinski.offboarding.application.RouterFixture.idOf(email).toString();
    }

    @When("security announces another deletion request for {word}")
    public void anotherDeletionRequested(String email) {
        // a genuinely new fact — a fresh id, not a replay of the first announcement
        announced.addAll(router.handle(Source.SECURITY,
                "{\"id\":\"" + java.util.UUID.randomUUID() + "\",\"type\":\"ACCOUNT_DELETION_REQUESTED\","
                        + "\"email\":\"" + email + "\",\"userId\":\"" + idOf(email) + "\",\"version\":1}"));
    }

    @When("security replays the deletion FACT for {word}")
    public void deletionFactReplayed(String email) {
        deletionRequested(email);   // byte-for-byte the fact that opened the case
    }

    @When("security announces a deletion request that names no account")
    public void deletionRequestNamingNoAccount() {
        announced.addAll(router.handle(Source.SECURITY,
                "{\"id\":\"" + java.util.UUID.randomUUID() + "\",\"type\":\"ACCOUNT_DELETION_REQUESTED\","
                        + "\"version\":1}"));
    }

    @When("security announces a deletion request with a garbled identity")
    public void deletionRequestWithGarbledIdentity() {
        announced.addAll(router.handle(Source.SECURITY,
                "{\"id\":\"not-a-uuid\",\"type\":\"ACCOUNT_DELETION_REQUESTED\","
                        + "\"email\":\"mallory@example.com\",\"version\":1}"));
    }

    @Given("{word} confirmed its PURGE for {word}")
    @When("{word} confirms its PURGE for {word}")
    public void participantConfirms(String participant, String email) {
        announced.addAll(router.handle(Source.participant(participant),
                "{\"type\":\"USER_CONTENT_PURGED\",\"userId\":\"" + idOf(email) + "\",\"version\":1}"));
    }

    @When("{word} confirms its PURGE for {word} echoing the PURGE command")
    public void participantConfirmsEchoingTheCommand(String participant, String email) {
        confirmEchoing(participant, email, commandedSagaId());
    }

    @When("every content service confirms its PURGE for {word} echoing the PURGE command the portal gave up on")
    public void everyParticipantConfirmsTheAbandonedCommand(String email) {
        // the FIRST command is the one the portal later gave up on — a newer case for the same
        // account may have commanded again since, and that one was not given up
        String sagaId = firstCommandedSagaId();
        for (String participant : List.of("memes", "comments", "collections")) {
            confirmEchoing(participant, email, sagaId);
        }
    }

    private void confirmEchoing(String participant, String email, String sagaId) {
        announced.addAll(router.handle(Source.participant(participant),
                "{\"type\":\"USER_CONTENT_PURGED\",\"userId\":\"" + idOf(email) + "\","
                        + "\"sagaId\":\"" + sagaId + "\",\"version\":1}"));
    }


    /** The saga the (latest) purge command carried — what a fresh confirmation would echo. */
    private String commandedSagaId() {
        List<JsonNode> commands = allOn(Destination.PARTICIPANTS);
        assertFalse(commands.isEmpty(), "no purge command went out to echo");
        return commands.get(commands.size() - 1).path("sagaId").asText();
    }

    /** The saga the FIRST purge command carried — what a late echo of an old case would carry. */
    private String firstCommandedSagaId() {
        List<JsonNode> commands = allOn(Destination.PARTICIPANTS);
        assertFalse(commands.isEmpty(), "no purge command went out to echo");
        return commands.get(0).path("sagaId").asText();
    }

    @Given("the announcement reached security")
    public void announcementReachedSecurity() {
        List<SagaMessage> outcomes = announced.stream()
                .filter(o -> o.destination().equals(Destination.SECURITY)).toList();
        assertFalse(outcomes.isEmpty(), "there is no announcement to have reached security");
        // delivered and consumed; the story moves on. Nothing to tell the saga about it: the
        // verdict left in the transaction that finished the case, and getting it to security is
        // the outbox's business, not the case's (until 2026-11-28 this step marked the saga
        // announced, which is what kept the sweep from saying it again)
        announced.removeAll(outcomes);
    }

    @When("the PURGE deadline passes")
    public void deadlinePasses() {
        now = now.plus(TIMEOUT).plusSeconds(1);
        announced.addAll(router.sweepOverdue());
    }

    @Given("the PURGE deadline passed and every retry was exhausted")
    @When("the PURGE deadline passes and every retry is exhausted")
    public void deadlinePassesAndRetriesRunOut() {
        // one deadline per retry, plus the one that finally capitulates: each charged re-command
        // buys the participant another whole timeout, so exhausting the budget takes
        // (retries + 1) x TIMEOUT of silence — not (retries + 1) sweeps of the same instant
        for (int sweep = 0; sweep <= SweepOverdue.DEFAULT_MAX_RETRIES; sweep++) {
            now = now.plus(TIMEOUT).plusSeconds(1);
            announced.addAll(router.sweepOverdue());
        }
    }

    @When("the next SWEEP comes around")
    public void nextSweepComesAround() {
        // a couple of sweep intervals later: nothing is overdue yet, and a settled case owes nothing
        now = now.plus(Duration.ofSeconds(30));
        announced.addAll(router.sweepOverdue());
    }

    @When("the RETENTION period passes")
    public void retentionPeriodPasses() {
        now = now.plus(SweepOverdue.DEFAULT_RETENTION).plusSeconds(1);
        announced.addAll(router.sweepOverdue());
    }

    @Then("a PURGE command for {word} goes out to the content services")
    public void purgeCommandWentOut(String email) {
        JsonNode command = onlyOn(Destination.PARTICIPANTS);
        assertEquals("PURGE_USER_CONTENT", command.path("type").asText());
        assertEquals(idOf(email), command.path("userId").asText(), "the command names the leaver by id");
        assertTrue(command.hasNonNull("sagaId"), "participants confirm by saga");
    }

    @Then("the PURGE command carries the choices memes={word} and comments={word}")
    public void purgeCommandCarriesPolicy(String memesRule, String commentsRule) {
        JsonNode policy = onlyOn(Destination.PARTICIPANTS).path("policy");
        assertEquals(memesRule, policy.path("memes").asText());
        assertEquals(commentsRule, policy.path("comments").asText());
    }

    @Then("every PURGE command carries the choices memes={word} and comments={word}")
    public void everyPurgeCommandCarriesPolicy(String memesRule, String commentsRule) {
        // the retry must repeat the ORIGINAL command — the choices stored with the saga, not the
        // participants' defaults; every command on the wire carries them identically
        List<JsonNode> commands = allOn(Destination.PARTICIPANTS);
        assertFalse(commands.isEmpty(), "no purge command went out to carry the choices");
        for (JsonNode command : commands) {
            JsonNode policy = command.path("policy");
            assertEquals(memesRule, policy.path("memes").asText(),
                    "the choices must survive into: " + command);
            assertEquals(commentsRule, policy.path("comments").asText(),
                    "the choices must survive into: " + command);
        }
    }

    @Then("the portal commands the ERASURE of the content of {word}")
    public void erasureCommanded(String email) {
        JsonNode command = onlyCommandOfType(SagaMessages.ERASE_COMMAND);
        assertEquals(idOf(email), command.path("userId").asText(), "the command names the leaver by id");
        assertTrue(command.hasNonNull("sagaId"),
                "the closure names the case it closes, like every other command of this saga");
    }

    @Then("the ERASURE command carries the choices memes={word} and comments={word}")
    public void erasureCommandCarriesPolicy(String memesRule, String commentsRule) {
        // the participants apply the rule at ERASURE time — the mark must change nothing — so the
        // choices the leaver made have to survive all the way to the closure, not just to the mark
        JsonNode policy = onlyCommandOfType(SagaMessages.ERASE_COMMAND).path("policy");
        assertEquals(memesRule, policy.path("memes").asText());
        assertEquals(commentsRule, policy.path("comments").asText());
    }

    @Then("the portal commands the RESTORE of the content of {word}")
    public void restoreCommanded(String email) {
        JsonNode command = onlyCommandOfType(SagaMessages.RESTORE_COMMAND);
        assertEquals(idOf(email), command.path("userId").asText(), "the command names the leaver by id");
        assertTrue(command.path("policy").isMissingNode() || command.path("policy").isNull(),
                "putting content back needs no policy: " + command);
    }

    @Then("the RESTORE is commanded before the OUTCOME is announced")
    public void restorePrecedesTheOutcome() {
        // ORDER, not merely presence: the compensation is what makes the apology true
        String type = SagaMessages.RESTORE_COMMAND;
        int command = indexOfFirst(o -> o.destination().equals(Destination.PARTICIPANTS)
                && payloadOf(o).path("type").asText().equals(type));
        int outcome = indexOfFirst(o -> o.destination().equals(Destination.SECURITY));
        assertTrue(command >= 0, "no " + type + " command went out at all: " + announced);
        assertTrue(outcome >= 0, "no outcome was announced at all: " + announced);
        assertTrue(command < outcome,
                "the restoration must be on the wire before the outcome that ends the case");
    }

    @Given("security said the account of {word} is gone")
    @When("security says the account of {word} is gone")
    public void theAccountIsGone(String email) {
        accountAnswer("ACCOUNT_GONE", email);
    }

    @When("security says the account of {word} stays")
    public void theAccountStays(String email) {
        accountAnswer("ACCOUNT_STAYS", email);
    }

    /** Security echoes the portal's own handle, read off the outcome it answers. */
    private void accountAnswer(String type, String email) {
        String caseId = onlyOn(Destination.SECURITY).path("caseId").asText();
        assertEquals(email, onlyOn(Destination.SECURITY).path("email").asText());
        announced.addAll(router.handle(Source.SECURITY,
                "{\"type\":\"" + type + "\",\"caseId\":\"" + caseId + "\",\"version\":1}"));
    }

    @Then("no ERASURE is commanded yet")
    public void noErasure() {
        assertEquals(0, commandsOfType(SagaMessages.ERASE_COMMAND).size(), "erased too soon: " + announced);
    }

    @Then("the portal commands the content of {word} RESTORED {int} times")
    public void restored(String email, int times) {
        List<JsonNode> restored = commandsOfType(SagaMessages.RESTORE_COMMAND);
        assertEquals(times, restored.size(), "got " + announced);
        restored.forEach(command -> assertEquals(idOf(email), command.path("userId").asText()));
    }

    private List<JsonNode> commandsOfType(String type) {
        return allOn(Destination.PARTICIPANTS).stream()
                .filter(command -> type.equals(command.path("type").asText()))
                .toList();
    }

    @Then("the portal announces the content of {word} purged")
    public void portalPurgedAnnounced(String email) {
        JsonNode outcome = onlyOn(Destination.SECURITY);
        assertEquals("PORTAL_CONTENT_PURGED", outcome.path("type").asText());
        assertEquals(email, outcome.path("email").asText());
    }

    @Then("the portal announces the PURGE for {word} failed")
    public void purgeFailureAnnounced(String email) {
        JsonNode outcome = onlyOn(Destination.SECURITY);
        assertEquals("PORTAL_PURGE_FAILED", outcome.path("type").asText());
        assertEquals(email, outcome.path("email").asText());
    }

    @Then("the PURGE command for {word} is sent again")
    public void purgeCommandResent(String email) {
        List<JsonNode> commands = allOn(Destination.PARTICIPANTS);
        assertEquals(2, commands.size(), "the original command and exactly one re-send");
        for (JsonNode command : commands) {
            assertEquals("PURGE_USER_CONTENT", command.path("type").asText());
            assertEquals(idOf(email), command.path("userId").asText(), "the command names the leaver by id");
        }
        assertEquals(commands.get(0).path("sagaId").asText(), commands.get(1).path("sagaId").asText(),
                "the re-send commands the SAME saga, not a fork");
    }

    @Then("a fresh PURGE command for {word} opens a brand-new CASE")
    public void freshPurgeCommandOpensANewCase(String email) {
        // the MARK commands only: the participants' topic also carries the closure that ended the
        // first case, which is a different message about the same address
        List<JsonNode> commands = allOn(Destination.PARTICIPANTS).stream()
                .filter(command -> SagaMessages.MARK_COMMAND.equals(command.path("type").asText()))
                .toList();
        assertEquals(2, commands.size(), "the command of the finished case and the fresh one");
        for (JsonNode command : commands) {
            assertEquals(idOf(email), command.path("userId").asText(), "the command names the leaver by id");
        }
        assertNotEquals(commands.get(0).path("sagaId").asText(), commands.get(1).path("sagaId").asText(),
                "past retention the portal remembers nothing: the replayed fact opens a NEW case");
    }

    @Then("the portal never announces the content of {word} purged")
    public void portalPurgedNeverAnnounced(String email) {
        for (JsonNode outcome : allOn(Destination.SECURITY)) {
            assertFalse("PORTAL_CONTENT_PURGED".equals(outcome.path("type").asText())
                            && email.equals(outcome.path("email").asText()),
                    "a late confirmation may not rewrite the announced outcome: " + outcome);
        }
    }

    @Then("the failure names {word} among the participants that already purged")
    public void failureNamesThePartialPurge(String participant) {
        JsonNode confirmed = onlyOn(Destination.SECURITY).path("confirmed");
        boolean named = false;
        for (JsonNode name : confirmed) {
            named |= participant.equals(name.asText());
        }
        assertTrue(named, "the failure must disclose the partial purge: " + confirmed);
    }

    @Then("no OUTCOME is announced yet")
    @Then("no OUTCOME is announced again")
    public void nothingAnnounced() {
        List<SagaMessage> outcomes = announced.stream()
                .filter(o -> o.destination().equals(Destination.SECURITY)).toList();
        assertEquals(List.of(), outcomes, "no outcome may be announced yet");
    }

    /**
     * The one command of a given type on the participants' topic. Filtering by type is what the
     * three-command saga costs the test world: the topic now carries the mark, its retries and the
     * one message that ends the case, all keyed by the same address.
     */
    private JsonNode onlyCommandOfType(String type) {
        List<JsonNode> matching = allOn(Destination.PARTICIPANTS).stream()
                .filter(command -> type.equals(command.path("type").asText()))
                .toList();
        assertEquals(1, matching.size(),
                "expected exactly one " + type + " command, got " + announced);
        return matching.get(0);
    }

    private int indexOfFirst(java.util.function.Predicate<SagaMessage> match) {
        for (int i = 0; i < announced.size(); i++) {
            if (match.test(announced.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private JsonNode payloadOf(SagaMessage outgoing) {
        try {
            return mapper.readTree(outgoing.payload());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode onlyOn(Destination audience) {
        List<JsonNode> matching = allOn(audience);
        assertEquals(1, matching.size(), "expected exactly one event for " + audience + ", got " + announced);
        return matching.get(0);
    }

    private List<JsonNode> allOn(Destination audience) {
        return announced.stream()
                .filter(o -> o.destination() == audience)
                .map(o -> {
                    try {
                        return mapper.readTree(o.payload());
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                })
                .toList();
    }
}
