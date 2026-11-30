package com.netcore5g.amf.service;

import java.util.Set;

/**
 * 5GMM (5G Mobility Management) registration states of a UE, simplified.
 *
 * Allowed transitions:
 *
 *   DEREGISTERED --register--> REGISTERING --SMF ok--> REGISTERED
 *         ^                        |                       |
 *         +-------SMF failed-------+                       |
 *         +-----------------deregister---------------------+
 *
 * Encoding the transitions in the enum itself (instead of scattered if/else) makes
 * illegal moves impossible to miss and easy to unit test.
 */
public enum UeState {
    DEREGISTERED,
    REGISTERING,
    REGISTERED;

    /** States this state may move to. A method (not a field) so constants can refer to later ones. */
    public Set<UeState> next() {
        return switch (this) {
            case DEREGISTERED -> Set.of(REGISTERING);
            case REGISTERING -> Set.of(REGISTERED, DEREGISTERED);
            case REGISTERED -> Set.of(DEREGISTERED);
        };
    }

    public boolean canMoveTo(UeState target) {
        return next().contains(target);
    }
}
