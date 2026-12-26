package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.orchestration.test.AnyBroker;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.Architecture;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The broker between the parts, laid out as it is deployed: topics, and consumer groups that each
 * read their own copy of a topic. Two consequences, both production's and both
 * {@code ClosureArchitecture}'s in portal-specs: one group's failure never holds another back, and a
 * topic two conversations share — a participant's confirmation beside its cascade — reaches every
 * group that reads it, which has to ignore what is not its.
 *
 * <p>The broker swallows whatever a consumer throws and redelivers; so the wrapper every consumer
 * gets writes the throw down first, and after every delivery hands control to whoever watches the
 * laws.
 *
 * <p>Time (stage 5) comes over the wire too: a tick is a record on the clock's topic, drawn by the
 * broker among the others, and what is held — a post written but not yet relayed, or every copy
 * for a group whose consumer is down — goes out on the first tick at or after its hour.
 */
public final class Wire {

    // the deployed topics: SagaTopics, KafkaMemeEvents, KafkaCommentEvents, PurgeCommandsConsumer,
    // and security's two outbox topics
    public static final String SECURITY_EVENTS = "security-events";
    public static final String MAIL = "mail";
    public static final String CONTENT_COMMANDS = "content-commands";
    public static final String MEMES_EVENTS = "memes-events";
    public static final String COMMENTS_EVENTS = "comments-events";
    public static final String COLLECTIONS_EVENTS = "usercollections-events";
    public static final String OFFBOARDING_EVENTS = "offboarding-events";
    /** Not a deployed topic: the lab's ticks. */
    public static final String CLOCK = "clock";

    /** One record on a topic, as an outbox's relay or a consumer hands it to the broker. */
    public record Post(String topic, String key, Message message) {
    }

    /**
     * One consumer group's copy of a post. The broker's key is the group's partition — group,
     * topic and the record's key — so under PER_KEY each group reads each partition in order and no
     * group waits for another, which is what Kafka promises and no more.
     */
    public record Copy(String group, Post post) {

        String partition() {
            return group + " reading " + post.topic() + "/" + post.key();
        }
    }

    /** A consumer that threw, and on what. */
    public record Failure(String consumer, String messageId, RuntimeException cause) {

        public boolean refusedByArchitecture() {
            return cause instanceof Architecture.DistributedTransaction;
        }

        @Override
        public String toString() {
            return consumer + " rzucił na " + messageId + ": " + cause;
        }
    }

    private record Held<T>(T what, Instant until) {
    }

    private final AnyBroker<Copy> broker;
    private final Clock clock;
    private final Map<String, List<String>> groupsReading = new LinkedHashMap<>();
    private final List<Post> posted = new ArrayList<>();
    private final List<Failure> failures = new ArrayList<>();
    private final List<Held<Predicate<Post>>> unrelayed = new ArrayList<>();
    private final Map<String, Instant> groupsDown = new LinkedHashMap<>();
    private final List<Held<Post>> heldPosts = new ArrayList<>();
    private final List<Held<Copy>> heldCopies = new ArrayList<>();
    private Runnable afterEachDelivery = () -> {
    };

    Wire(World.Contract contract, Clock clock) {
        this.broker = AnyBroker.guaranteeing(contract.delivery(), contract.order(), Copy::partition);
        this.clock = clock;
    }

    /** The relay of the outbox that writes these posts is down until {@code until}: written, not sent. */
    public void unrelayedUntil(Predicate<Post> which, Instant until) {
        unrelayed.add(new Held<>(which, until));
    }

    /** {@code group}'s consumer is down until {@code until}: its copies wait for it. */
    public void downUntil(String group, Instant until) {
        groupsDown.put(group, until);
    }

    /** Whether a post like this is written and not yet sent: what {@code markStillWaiting} asks. */
    public boolean stillUnsent(Predicate<Post> which) {
        return heldPosts.stream().anyMatch(held -> which.test(held.what()));
    }

    /** {@code times} ticks for the group that keeps the time, drawn by the broker among the rest. */
    public void tick(int times) {
        Post tick = new Post(CLOCK, CLOCK, new Message.Tick());
        for (int i = 0; i < times; i++) {
            broker.enqueue(new Copy(World.TIME, tick));
        }
    }

    /** Sends what was held and whose hour has come, in the order it was held. */
    void releaseDue() {
        Instant now = clock.instant();
        List<Held<Post>> posts = heldPosts.stream().filter(held -> !now.isBefore(held.until())).toList();
        heldPosts.removeAll(posts);
        posts.forEach(held -> publish(held.what()));
        List<Held<Copy>> copies = heldCopies.stream().filter(held -> !now.isBefore(held.until())).toList();
        heldCopies.removeAll(copies);
        copies.forEach(held -> broker.enqueue(held.what()));
    }

    /** Where every outbox's relay and every consumer hands a post. */
    public Broker<Post> topics() {
        return this::publish;
    }

    /**
     * One consumer: {@code group} reading {@code topic}. It takes only the copies addressed to it;
     * a throw is written down before the broker hears it.
     */
    public void consume(String group, String topic, Consumer<Post> handler) {
        groupsReading.computeIfAbsent(topic, ignored -> new ArrayList<>()).add(group);
        broker.subscribe(Copy.class, message -> {
            Copy copy = message.payload();
            if (!copy.group().equals(group) || !copy.post().topic().equals(topic)) {
                return;
            }
            try {
                handler.accept(copy.post());
            } catch (RuntimeException failed) {
                failures.add(new Failure(group + " czytając " + topic, message.id(), failed));
                throw failed;
            } finally {
                afterEachDelivery.run();
            }
        });
    }

    /** Called after every delivery, whether its consumer finished or threw. */
    public void afterEachDelivery(Runnable observer) {
        this.afterEachDelivery = observer;
    }

    public AnyBroker<Copy> broker() {
        return broker;
    }

    /** Every post any part handed over, whether or not a group reads its topic. */
    public List<Post> posted() {
        return List.copyOf(posted);
    }

    /** Every time a consumer threw, in order. */
    public List<Failure> failures() {
        return List.copyOf(failures);
    }

    /** What {@code group} was handed on {@code topic}, in delivery order, duplicates included. */
    public List<Message> deliveredTo(String group, String topic) {
        return broker.delivered().stream()
                .map(AnyBroker.Message::payload)
                .filter(copy -> copy.group().equals(group) && copy.post().topic().equals(topic))
                .map(copy -> copy.post().message())
                .toList();
    }

    private void publish(Post post) {
        Instant now = clock.instant();
        for (Held<Predicate<Post>> relay : unrelayed) {
            if (now.isBefore(relay.until()) && relay.what().test(post)) {
                heldPosts.add(new Held<>(post, relay.until()));
                return;
            }
        }
        posted.add(post);
        for (String group : groupsReading.getOrDefault(post.topic(), List.of())) {
            Instant up = groupsDown.get(group);
            if (up != null && now.isBefore(up)) {
                heldCopies.add(new Held<>(new Copy(group, post), up));
            } else {
                broker.enqueue(new Copy(group, post));
            }
        }
    }
}
