package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.orchestration.test.AnyBroker;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.Estate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The broker between the parts, laid out as it is deployed: topics, and consumer groups that each
 * read their own copy of a topic. Two consequences, both production's and both
 * {@code ClosureEstate}'s in portal-specs: one group's failure never holds another back, and a
 * topic two conversations share — a participant's confirmation beside its cascade — reaches every
 * group that reads it, which has to ignore what is not its.
 *
 * <p>The broker swallows whatever a consumer throws and redelivers; so the wrapper every consumer
 * gets writes the throw down first, and after every delivery hands control to whoever watches the
 * laws.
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

        public boolean refusedByEstate() {
            return cause instanceof Estate.DistributedTransaction;
        }

        @Override
        public String toString() {
            return consumer + " rzucił na " + messageId + ": " + cause;
        }
    }

    private final AnyBroker<Copy> broker;
    private final Map<String, List<String>> groupsReading = new LinkedHashMap<>();
    private final List<Post> posted = new ArrayList<>();
    private final List<Failure> failures = new ArrayList<>();
    private Runnable afterEachDelivery = () -> {
    };

    Wire(World.Contract contract) {
        this.broker = AnyBroker.guaranteeing(contract.delivery(), contract.order(), Copy::partition);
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
        posted.add(post);
        groupsReading.getOrDefault(post.topic(), List.of())
                .forEach(group -> broker.enqueue(new Copy(group, post)));
    }
}
