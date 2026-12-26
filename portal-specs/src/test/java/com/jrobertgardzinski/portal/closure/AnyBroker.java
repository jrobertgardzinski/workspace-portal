package com.jrobertgardzinski.portal.closure;

import com.jrobertgardzinski.orchestration.test.messaging.Broker;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A broker known only by what it guarantees, and it guarantees little: every message comes at least
 * once, in the order of its key or in none ({@link Order}). Everything else it does on purpose, as
 * a seeded adversary chooses ({@link #deliverAll(long)}): a message comes again, late, or before an
 * earlier one. A run that breaks the code says its seed, and the same seed breaks it again.
 *
 * <p>A duplicate may come at any later moment, even after later messages of its key. A consumer that
 * throws gets the message again; after {@value #MAX_FAILED_ATTEMPTS} failures it goes to
 * {@link #deadLetters()}. Until then it keeps its place, so under PER_KEY it holds back the ones
 * behind it. Events arrive from an {@link InMemoryOutbox}, after their transaction commits.
 *
 * @param <E> the events
 */
final class AnyBroker<E> implements Broker<E> {

    /** What order first deliveries keep. */
    public enum Order {
        PER_KEY,
        NONE
    }

    /** One message: {@code id} is the same on every delivery of it, so an inbox can spot a duplicate. */
    public record Message<E>(String id, String key, E payload) {
    }

    /** A duplicate comes at most this many times more, so a run ends. */
    static final int MAX_EXTRA_DELIVERIES = 2;

    /** Failures of consumers on one message before it is set aside. */
    static final int MAX_FAILED_ATTEMPTS = 5;

    private static final int SANE_LIMIT = 100_000;

    private record Subscription<E, T extends E>(Class<T> type, Consumer<Message<T>> observer) {

        @SuppressWarnings("unchecked")
        void offer(Message<E> message) {
            if (type.isInstance(message.payload())) {
                observer.accept((Message<T>) message);
            }
        }
    }

    /** A message on its way; {@code again} is a duplicate, which keeps no order. */
    private record Waiting<E>(Message<E> message, long sequence, boolean again) {
    }

    private final Order order;
    private final Function<E, String> keyOf;
    private final List<Subscription<E, ?>> subscriptions = new ArrayList<>();
    private final List<Waiting<E>> waiting = new ArrayList<>();
    private final List<Message<E>> delivered = new ArrayList<>();
    private final List<Message<E>> deadLetters = new ArrayList<>();
    private final Map<String, Integer> extraDeliveries = new HashMap<>();
    private final Map<String, Integer> failures = new HashMap<>();
    private long sequence;

    /** @param keyOf the message key, e.g. the aggregate's id: what {@link Order#PER_KEY} keeps in order */
    AnyBroker(Order order, Function<E, String> keyOf) {
        this.order = order;
        this.keyOf = keyOf;
    }

    public <T extends E> void subscribe(Class<T> type, Consumer<Message<T>> observer) {
        subscriptions.add(new Subscription<>(type, observer));
    }

    @Override
    public void enqueue(E event) {
        waiting.add(new Waiting<>(new Message<>("message-" + sequence, keyOf.apply(event), event), sequence, false));
        sequence++;
    }

    /** Delivers until nothing is left, the messages the deliveries caused included, as the seed's adversary chooses. */
    public void deliverAll(long seed) {
        Random adversary = new Random(seed);
        for (int steps = 0; !waiting.isEmpty(); steps++) {
            if (steps == SANE_LIMIT) {
                throw new IllegalStateException(SANE_LIMIT + " deliveries and still going: an event loop?");
            }
            deliverOne(adversary);
        }
    }

    /** Every delivery that reached the consumers without one of them throwing, in order, duplicates included. */
    public List<Message<E>> delivered() {
        return List.copyOf(delivered);
    }

    /** What the consumers failed on {@value #MAX_FAILED_ATTEMPTS} times, set aside. */
    public List<Message<E>> deadLetters() {
        return List.copyOf(deadLetters);
    }

    private void deliverOne(Random adversary) {
        List<Waiting<E>> candidates = deliverable();
        Waiting<E> next = candidates.get(adversary.nextInt(candidates.size()));
        waiting.remove(next);
        Message<E> message = next.message();

        if (!offer(message)) {
            if (failures.merge(message.id(), 1, Integer::sum) >= MAX_FAILED_ATTEMPTS) {
                deadLetters.add(message);
            } else {
                // it keeps its place: under PER_KEY the ones behind it wait for it
                waiting.add(next);
            }
            return;
        }
        delivered.add(message);
        if (extraDeliveries.getOrDefault(message.id(), 0) < MAX_EXTRA_DELIVERIES
                && adversary.nextInt(3) == 0) {
            extraDeliveries.merge(message.id(), 1, Integer::sum);
            waiting.add(new Waiting<>(message, next.sequence(), true));
        }
    }

    /** False when a consumer threw: the message did not get through. */
    private boolean offer(Message<E> message) {
        try {
            subscriptions.forEach(subscription -> subscription.offer(message));
            return true;
        } catch (RuntimeException consumerFailed) {
            return false;
        }
    }

    /** Duplicates may come any time; a first delivery only when its order lets it. */
    private List<Waiting<E>> deliverable() {
        List<Waiting<E>> candidates = new ArrayList<>(waiting.stream().filter(Waiting::again).toList());
        List<Waiting<E>> first = waiting.stream().filter(w -> !w.again())
                .sorted(Comparator.comparingLong(Waiting::sequence)).toList();
        switch (order) {
            case NONE -> candidates.addAll(first);
            case PER_KEY -> {
                Map<String, Waiting<E>> headOfKey = new LinkedHashMap<>();
                first.forEach(w -> headOfKey.putIfAbsent(w.message().key(), w));
                candidates.addAll(headOfKey.values());
            }
        }
        return candidates;
    }
}
