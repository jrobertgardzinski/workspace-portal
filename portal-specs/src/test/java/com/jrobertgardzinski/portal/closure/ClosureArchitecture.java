package com.jrobertgardzinski.portal.closure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.closure.ClosureConfirmation;
import com.jrobertgardzinski.closure.ClosureConfirmations;
import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.closure.ClosureOutcome;
import com.jrobertgardzinski.collections.closure.CollectionsClosureParticipant;
import com.jrobertgardzinski.collections.deletion.CollectionsDeletionParticipant;
import com.jrobertgardzinski.collections.domain.FakeCollectionRepository;
import com.jrobertgardzinski.collections.usecase.MarkUserItemsForErasure;
import com.jrobertgardzinski.collections.usecase.PurgeDeletedItem;
import com.jrobertgardzinski.collections.usecase.PurgeUserItems;
import com.jrobertgardzinski.collections.usecase.RestoreUserItems;
import com.jrobertgardzinski.comments.closure.CommentsClosureParticipant;
import com.jrobertgardzinski.comments.deletion.CommentsDeletionParticipant;
import com.jrobertgardzinski.comments.domain.CommentEvents;
import com.jrobertgardzinski.comments.domain.FakeCommentRepository;
import com.jrobertgardzinski.comments.domain.FakeCommentVotes;
import com.jrobertgardzinski.comments.usecase.DeleteThread;
import com.jrobertgardzinski.comments.usecase.MarkUserCommentsForErasure;
import com.jrobertgardzinski.comments.usecase.PurgeUserComments;
import com.jrobertgardzinski.comments.usecase.RestoreUserComments;
import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.DeletionMessages;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.closure.MemesClosureParticipant;
import com.jrobertgardzinski.memes.domain.FakeMemeRepository;
import com.jrobertgardzinski.memes.domain.FakePurgePolicyOverride;
import com.jrobertgardzinski.memes.domain.FakeVoteRepository;
import com.jrobertgardzinski.memes.domain.MemeContentIndex;
import com.jrobertgardzinski.memes.domain.MemeEvents;
import com.jrobertgardzinski.memes.domain.TagRepository;
import com.jrobertgardzinski.memes.usecase.MarkUserContentForErasure;
import com.jrobertgardzinski.memes.usecase.PurgeUserContent;
import com.jrobertgardzinski.memes.usecase.RestoreUserContent;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.offboarding.application.Destination;
import com.jrobertgardzinski.offboarding.application.EventsRouter;
import com.jrobertgardzinski.offboarding.application.RenderingAnnouncer;
import com.jrobertgardzinski.offboarding.application.SagaMessage;
import com.jrobertgardzinski.offboarding.application.SagaMessages;
import com.jrobertgardzinski.offboarding.application.Source;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SettleContent;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.test.messaging.Broker;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import com.jrobertgardzinski.purge.PurgeRule;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.mockito.Mockito.mock;

/**
 * The account-closure saga deployed ONE way: the real router and the real three participants,
 * every part's rows in the database {@link Arrangement} gives that part, and between the parts a broker
 * known only by its contract ({@link AnyBroker}). Built anew for every run, because an arrangement is
 * one arrangement and a broker is one seed's adversary.
 *
 * <p>Where {@link ClosureInOneProcess} stages its transactions as snapshots of the whole world,
 * this one opens them where production does — in the database of the part whose work it is — so
 * the architecture can refuse anything one transaction would have to take back in two databases. That
 * refusal is the whole difference between a monolith and services as far as the code can tell,
 * which is why it is the thing this class leaves to the arrangement and nothing else.
 *
 * <p>A part's word to another leaves the way it leaves in production:
 * <ul>
 *   <li>the coordinator's, memes' and comments' through an outbox in their own database, so a
 *       command, a confirmation or a verdict leaves only if the work it speaks of committed. The
 *       coordinator's is the real one's port ({@code SagaAnnouncer}), spelt by the real
 *       {@link SagaMessages}, so nothing here copies what the deployed loop does — until
 *       2026-11-28 this class did: it published after {@code handle} and marked the saga
 *       announced, as {@code KafkaLoop#settleDeliveries} did, because that promise lived in the one
 *       layer this simulation cannot run;</li>
 *   <li>collections' from its consumer once the work is done, since it has no outbox and no
 *       transaction ({@code PurgeCommandsConsumer}).</li>
 * </ul>
 *
 * <p>The topics and the consumer groups are the deployed ones, and every group reads its own copy
 * of a topic ({@link Copy}). Two consequences, both production's: one group's failure never holds
 * another back, and a topic two conversations share — a participant's confirmation beside its
 * cascade announcement — reaches every group that reads it, which has to ignore what is not its.
 *
 * <p>Identity is not simulated beyond its boundary: the test plays it, announcing the closure on
 * its topic ({@link #identityClosesTheAccountOf}), reading the verdicts addressed to it and
 * answering that the account is gone, or that it stays once the test has said identity cannot
 * delete it ({@link #identityCannotDeleteTheAccount}).
 */
final class ClosureArchitecture {

    static final String OFFBOARDING = "offboarding";
    static final String MEMES = "memes";
    static final String COMMENTS = "comments";
    static final String COLLECTIONS = "collections";

    /** What an arrangement groups into services. Identity is not among them: the test plays it. */
    static final String[] PARTS = {OFFBOARDING, MEMES, COMMENTS, COLLECTIONS};

    /** The collection every seeded reference is saved in. */
    static final String FAVOURITES = "favourites";

    // the deployed topics — SagaTopics, KafkaMemeEvents, KafkaCommentEvents, PurgeCommandsConsumer
    static final String SECURITY_EVENTS = "security-events";
    static final String CONTENT_COMMANDS = "content-commands";
    static final String MEMES_EVENTS = "memes-events";
    static final String COMMENTS_EVENTS = "comments-events";
    static final String COLLECTIONS_EVENTS = "usercollections-events";
    static final String OFFBOARDING_EVENTS = "offboarding-events";

    /** Identity's consumer group on the verdicts' topic — the test, in its place. */
    private static final String SECURITY = "security";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC);
    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(2);

    /** One record on a topic, as an outbox's relay or a loop hands it to the broker. */
    record Post(String topic, String key, String json) {
    }

    /**
     * One consumer group's copy of a post. The broker's key is the group's partition — the group,
     * the topic and the record's key — so under {@code PER_KEY} each group reads each partition in
     * order and no group waits for another, which is what Kafka promises and no more.
     */
    record Copy(String group, Post post) {

        String partition() {
            return group + " reading " + post.topic() + "/" + post.key();
        }
    }

    /** A consumer that threw, and on what: the broker gives it the message again, the test reads why. */
    record Failure(String consumer, String messageId, RuntimeException cause) {

        @Override
        public String toString() {
            return consumer + " threw on " + messageId + ": " + cause;
        }
    }

    private final Arrangement arrangement;
    private final AnyBroker<Copy> broker;
    private final Map<String, List<String>> groupsReading = new LinkedHashMap<>();
    /** Where every outbox's relay and every loop's producer hands a post: the topic's readers each get a copy. */
    private final Broker<Post> topics = this::publish;
    private final List<Failure> failures = new ArrayList<>();
    private final List<JsonNode> toIdentity = new ArrayList<>();
    /** Whether identity fails to delete the account, and so answers that it stays. */
    private boolean accountStays;

    final FakeSagaStore sagas;
    private final EventsRouter router;

    final FakeMemeRepository memes;
    private final MarkUserContentForErasure markMemes;
    private final PurgeUserContent purgeMemes;
    private final MemesClosureParticipant memesParticipant;

    final FakeCommentRepository comments;
    private final MarkUserCommentsForErasure markComments;
    private final PurgeUserComments purgeComments;
    private final CommentEvents commentEvents;
    private final CommentsClosureParticipant commentsParticipant;

    final FakeCollectionRepository collections;
    private final MarkUserItemsForErasure markItems;
    private final PurgeUserItems purgeItems;
    private final CollectionsClosureParticipant collectionsParticipant;

    ClosureArchitecture(Arrangement arrangement, AnyBroker.Order order) {
        this.arrangement = arrangement;
        this.broker = new AnyBroker<>(order, Copy::partition);

        // ---- offboarding: the router over its scenarios, each in a transaction of its database,
        // each saying what it says through the port, into an outbox in that same database
        FakeTransactions offboardingDatabase = arrangement.database(OFFBOARDING);
        sagas = new FakeSagaStore(offboardingDatabase);
        InMemoryOutbox<Post> offboardingOutbox = new InMemoryOutbox<>(offboardingDatabase, topics);
        SagaAnnouncer announcer = new RenderingAnnouncer(new SagaMessages(MAPPER),
                said -> offboardingOutbox.append(postOf(said)));
        Set<String> participants = Set.of(MEMES, COMMENTS, COLLECTIONS);
        router = new EventsRouter(
                new OpenOffboarding(new BeginOffboarding(sagas, participants), announcer, CLOCK),
                new RecordPurgeConfirmation(new RecordConfirmation(sagas, participants), announcer, CLOCK),
                new SettleContent(new DecideByAccountFate(sagas), announcer, CLOCK),
                new SweepOverdueSagas(new SweepOverdue(sagas, PURGE_TIMEOUT), announcer, CLOCK),
                arrangement.runner(OFFBOARDING), MAPPER);
        // which arrival is whose is the adapter's to say, by topic, as SagaTopics#senderOf does
        consume(OFFBOARDING, SECURITY_EVENTS, post -> offboardingHears(Source.SECURITY, post));
        consume(OFFBOARDING, MEMES_EVENTS, post -> offboardingHears(Source.participant(MEMES), post));
        consume(OFFBOARDING, COMMENTS_EVENTS, post -> offboardingHears(Source.participant(COMMENTS), post));
        consume(OFFBOARDING, COLLECTIONS_EVENTS, post -> offboardingHears(Source.participant(COLLECTIONS), post));

        // ---- memes: its rows, its outbox and its transactions, all in its database (a part's
        // database IS its Transactions: the participant is handed it as production hands it the
        // engine its scenarios run on)
        FakeTransactions memesDatabase = arrangement.database(MEMES);
        memes = new FakeMemeRepository(memesDatabase);
        InMemoryOutbox<Post> memesOutbox = new InMemoryOutbox<>(memesDatabase, topics);
        MemeEvents memeEvents = memeId -> MemeDeleted.of(memeId).ifPresent(deleted ->
                memesOutbox.append(new Post(MEMES_EVENTS, memeId, written(deleted.fields()))));
        markMemes = new MarkUserContentForErasure(memes, CLOCK);
        purgeMemes = new PurgeUserContent(memes, memes, new FakeVoteRepository(memesDatabase),
                mock(MemeContentIndex.class), mock(TagRepository.class), memeEvents,
                new FakePurgePolicyOverride(memesDatabase), new PurgeRule.Delete());
        memesParticipant = new MemesClosureParticipant(markMemes, new RestoreUserContent(memes),
                purgeMemes, confirmationsThrough(memesOutbox, MEMES_EVENTS), Observations.silent(),
                memesDatabase);
        consume(MEMES, CONTENT_COMMANDS, post -> memesParticipant.handle(commandFor(MEMES, post)));

        // ---- comments: the saga's participant and the cascade's hop share the rows, the outbox
        // and the transaction manager, as they share the service
        FakeTransactions commentsDatabase = arrangement.database(COMMENTS);
        comments = new FakeCommentRepository(commentsDatabase);
        FakeCommentVotes commentVotes = new FakeCommentVotes(commentsDatabase);
        InMemoryOutbox<Post> commentsOutbox = new InMemoryOutbox<>(commentsDatabase, topics);
        commentEvents = (memeId, commentIds) -> CommentsDeleted.of(memeId, commentIds).ifPresent(deleted ->
                commentsOutbox.append(new Post(COMMENTS_EVENTS, memeId, written(deleted.fields()))));
        markComments = new MarkUserCommentsForErasure(comments, CLOCK);
        purgeComments = new PurgeUserComments(comments, comments, commentVotes, new PurgeRule.Delete());
        commentsParticipant = new CommentsClosureParticipant(markComments,
                new RestoreUserComments(comments), purgeComments, commentEvents,
                confirmationsThrough(commentsOutbox, COMMENTS_EVENTS), Observations.silent(), commentsDatabase);
        CommentsDeletionParticipant threads = new CommentsDeletionParticipant(
                new DeleteThread(comments, comments, commentVotes), commentEvents, commentsDatabase);
        consume(COMMENTS, CONTENT_COMMANDS, post -> commentsParticipant.handle(commandFor(COMMENTS, post)));
        consume(COMMENTS, MEMES_EVENTS, post -> memeDeleted(post).ifPresent(threads::handle));

        // ---- collections: no outbox and no transaction, so every write commits alone
        collections = new FakeCollectionRepository(arrangement.database(COLLECTIONS));
        markItems = new MarkUserItemsForErasure(collections, CLOCK);
        purgeItems = new PurgeUserItems(collections);
        collectionsParticipant = new CollectionsClosureParticipant(markItems,
                new RestoreUserItems(collections), purgeItems, Observations.silent());
        CollectionsDeletionParticipant pointers =
                new CollectionsDeletionParticipant(new PurgeDeletedItem(collections));
        consume(COLLECTIONS, CONTENT_COMMANDS, this::collectionsHears);
        consume(COLLECTIONS, MEMES_EVENTS, post -> memeDeleted(post).ifPresent(pointers::handle));
        consume(COLLECTIONS, COMMENTS_EVENTS, post -> commentsDeleted(post).ifPresent(pointers::handle));

        // ---- identity, played by the test: it listens for the verdict and answers what became of the account
        consume(SECURITY, OFFBOARDING_EVENTS, this::identityHears);
    }

    /**
     * Identity closes the account and says so on its topic — the record that opens the case, shaped
     * as {@code OutboxClosureAnnouncer} shapes it and keyed by the address as it is keyed there.
     * Deterministic ids, so a seed replays the same run.
     */
    void identityClosesTheAccountOf(String email, UserId leaver) {
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("id", UUID.nameUUIDFromBytes(("fact:" + email).getBytes(StandardCharsets.UTF_8)).toString());
        fact.put("sagaId", UUID.nameUUIDFromBytes(("security-saga:" + email).getBytes(StandardCharsets.UTF_8)).toString());
        fact.put(ClosureMessages.Field.TYPE, ClosureMessages.ACCOUNT_DELETION_REQUESTED);
        fact.put("email", email);
        fact.put(ClosureMessages.Field.INITIATED_BY, ClosureInitiator.SELF.wire());
        fact.put("version", 1);
        fact.put(ClosureMessages.Field.USER_ID, leaver.toString());
        topics.enqueue(new Post(SECURITY_EVENTS, email, written(fact)));
    }

    /** From now on identity cannot delete the account: with everything hidden, it answers that the account stays. */
    void identityCannotDeleteTheAccount() {
        accountStays = true;
    }

    /**
     * Everything is hidden, so identity deletes the account, or cannot, and says which, as
     * {@code OutboxClosureAnnouncer} does.
     */
    private void identityHears(Post post) {
        JsonNode verdict = read(post.json());
        toIdentity.add(verdict);
        if (ClosureMessages.PORTAL_CONTENT_PURGED.equals(verdict.path(ClosureMessages.Field.TYPE).asText())) {
            String caseId = verdict.path(ClosureMessages.Field.CASE_ID).asText();
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("id", UUID.nameUUIDFromBytes(((accountStays ? "stays:" : "gone:") + caseId).getBytes(StandardCharsets.UTF_8)).toString());
            answer.put(ClosureMessages.Field.TYPE, accountStays ? ClosureMessages.ACCOUNT_STAYS : ClosureMessages.ACCOUNT_GONE);
            answer.put(ClosureMessages.Field.CASE_ID, caseId);
            answer.put("version", 1);
            topics.enqueue(new Post(SECURITY_EVENTS, verdict.path("email").asText(), written(answer)));
        }
    }

    /** The broker, for the test to let its adversary loose on and to read what it did. */
    AnyBroker<Copy> broker() {
        return broker;
    }

    Arrangement arrangement() {
        return arrangement;
    }

    /** Every time a consumer threw, in order. Nothing here injects a failure, so each one is the code's. */
    List<Failure> failures() {
        return List.copyOf(failures);
    }

    /**
     * What {@code group} was handed on {@code topic}, by type, in the order the broker delivered it,
     * duplicates included — what tells a run that tested something from one that did not.
     */
    List<String> typesDeliveredTo(String group, String topic) {
        return broker.delivered().stream()
                .map(AnyBroker.Message::payload)
                .filter(copy -> copy.group().equals(group) && copy.post().topic().equals(topic))
                .map(copy -> read(copy.post().json()).path(ClosureMessages.Field.TYPE).asText())
                .toList();
    }

    /** The type of every verdict identity was given, duplicates included. */
    List<String> verdicts() {
        return toIdentity.stream().map(verdict -> verdict.path(ClosureMessages.Field.TYPE).asText()).toList();
    }

    // ---- each part's own share of an erasure, for a transaction that would take all three ------

    /** The leaver's memes marked and destroyed by memes' own use cases, in whatever transaction is open. */
    void eraseMemesOf(UserId leaver) {
        markMemes.execute(leaver);
        purgeMemes.execute(leaver, Optional.empty());
    }

    /** The same in comments, the announcement of what went included, as its participant makes it. */
    void eraseCommentsOf(UserId leaver) {
        markComments.execute(leaver);
        purgeComments.execute(leaver, Optional.empty()).deletedByMeme().forEach(commentEvents::commentsDeleted);
    }

    /** The same in collections. */
    void eraseCollectionsOf(UserId leaver) {
        markItems.execute(leaver);
        purgeItems.execute(leaver);
    }

    // ---- the consumers -----------------------------------------------------------------------

    /**
     * One consumer: {@code group} reading {@code topic}. It takes only the copies addressed to it,
     * and a throw is written down before the broker hears it, so a failure the broker absorbs by
     * redelivering is still a failure the test can see.
     */
    private void consume(String group, String topic, Consumer<Post> handler) {
        groupsReading.computeIfAbsent(topic, ignored -> new ArrayList<>()).add(group);
        broker.subscribe(Copy.class, message -> {
            Copy copy = message.payload();
            if (!copy.group().equals(group) || !copy.post().topic().equals(topic)) {
                return;
            }
            try {
                handler.accept(copy.post());
            } catch (RuntimeException failed) {
                failures.add(new Failure(group + " reading " + topic, message.id(), failed));
                throw failed;
            }
        });
    }

    /** A post reaches every group that reads its topic, each as a copy of its own. */
    private void publish(Post post) {
        groupsReading.getOrDefault(post.topic(), List.of())
                .forEach(group -> broker.enqueue(new Copy(group, post)));
    }

    /**
     * The orchestrator's loop, which is all it is now: the record goes to its scenario, and the
     * scenario's transaction — opened in offboarding's database — commits the saga and what the
     * case said, which the outbox then hands to the broker.
     */
    private void offboardingHears(Source source, Post post) {
        router.handle(source, post.json());
    }

    /** Where an audience lives on the deployed architecture — {@code SagaTopics#topicFor}. */
    private static Post postOf(SagaMessage said) {
        String topic = said.destination() == Destination.PARTICIPANTS ? CONTENT_COMMANDS : OFFBOARDING_EVENTS;
        return new Post(topic, said.key(), said.payload());
    }

    /**
     * Collections' consumer, which confirms for its participant: no outbox, so the word goes out
     * after the work, and a mark that committed with its word unsent is redelivered and re-marked —
     * the participant's idempotence is the whole guarantee, as in {@code PurgeCommandsConsumer}.
     */
    private void collectionsHears(Post post) {
        ClosureCommand command = commandFor(null, post);
        if (collectionsParticipant.handle(command) instanceof ClosureOutcome.Reserved(int reserved)) {
            topics.enqueue(new Post(COLLECTIONS_EVENTS, command.sagaId(),
                    written(new ClosureConfirmation(command.sagaId(), command.userId(), reserved).fields())));
        }
    }

    /** A participant's confirmations, written into its outbox inside the transaction that marked. */
    private static ClosureConfirmations confirmationsThrough(InMemoryOutbox<Post> outbox, String topic) {
        return (sagaId, leaver, reserved) -> outbox.append(new Post(topic, sagaId,
                written(new ClosureConfirmation(sagaId, leaver, reserved).fields())));
    }

    /**
     * The command as the deployed listeners read it off the wire; {@code axis} names whose rule
     * the policy is searched for, and null is collections, which reads none.
     */
    private static ClosureCommand commandFor(String axis, Post post) {
        JsonNode command = read(post.json());
        JsonNode rule = axis == null ? null : command.path(ClosureMessages.Field.POLICY).path(axis);
        return new ClosureCommand(
                command.path(ClosureMessages.Field.TYPE).asText(),
                command.path(ClosureMessages.Field.SAGA_ID).asText(),
                ClosureCommand.userIdOf(command.path(ClosureMessages.Field.USER_ID).asText(null)).orElse(null),
                command.path(ClosureMessages.Field.INITIATED_BY).asText(),
                rule == null || rule.isMissingNode() ? Optional.empty() : Optional.of(rule.asText()));
    }

    /** {@code memes-events} carries the confirmations too: only a MEME_DELETED is the cascade's. */
    private static Optional<MemeDeleted> memeDeleted(Post post) {
        JsonNode event = read(post.json());
        if (!DeletionMessages.MEME_DELETED.equals(event.path(DeletionMessages.Field.TYPE).asText())) {
            return Optional.empty();
        }
        return MemeDeleted.of(event.path(DeletionMessages.Field.MEME_ID).asText());
    }

    /** And {@code comments-events}: only a COMMENTS_DELETED is. */
    private static Optional<CommentsDeleted> commentsDeleted(Post post) {
        JsonNode event = read(post.json());
        if (!DeletionMessages.COMMENTS_DELETED.equals(event.path(DeletionMessages.Field.TYPE).asText())) {
            return Optional.empty();
        }
        List<String> ids = new ArrayList<>();
        event.path(DeletionMessages.Field.COMMENT_IDS).forEach(id -> ids.add(id.asText()));
        return CommentsDeleted.of(event.path(DeletionMessages.Field.MEME_ID).asText(), ids);
    }

    private static String written(Map<String, ?> fields) {
        try {
            return MAPPER.writeValueAsString(fields);
        } catch (Exception impossible) {
            throw new IllegalStateException("could not serialise a message", impossible);
        }
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception unreadable) {
            throw new IllegalStateException("the architecture published something unreadable: " + json, unreadable);
        }
    }
}
