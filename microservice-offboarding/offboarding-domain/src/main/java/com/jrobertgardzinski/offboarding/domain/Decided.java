package com.jrobertgardzinski.offboarding.domain;

import java.util.UUID;

/**
 * A case whose account's fate is known, with everything the last command to the participants needs.
 * {@code policy}, {@code initiatedBy} and {@code userId} may be null, as they may on the case.
 */
public record Decided(UUID sagaId, AccountFate fate, UUID userId, String policy, String initiatedBy) {
}
