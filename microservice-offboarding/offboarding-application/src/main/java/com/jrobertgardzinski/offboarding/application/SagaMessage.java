package com.jrobertgardzinski.offboarding.application;

import java.util.UUID;

/**
 * One sentence of the saga as it travels: everything a transport needs to carry it, and nothing a
 * transport would have to decide. {@link SagaMessages} makes these; an adapter carries them.
 *
 * @param id          the message's identity on the wire, the same one {@code payload} carries in
 *                    its {@code id} field — so an outbox can key its row by it and a consumer can
 *                    recognise a redelivery as the duplicate it is
 * @param type        the message's {@code type}, for whoever stores it without reading the payload
 * @param sagaId      the case it belongs to, in this service's own terms — never on the wire as a
 *                    header, but what an adapter may name the message's trace after
 * @param destination who it is FOR; where that is on a deployment is the adapter's to say
 * @param key         the partition key: what keeps one case's messages in order on one partition
 * @param payload     the bytes, exactly as the pacts pin them
 */
public record SagaMessage(String id, String type, UUID sagaId, Destination destination, String key,
                          String payload) {
}
