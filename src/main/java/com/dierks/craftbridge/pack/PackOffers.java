package com.dierks.craftbridge.pack;

/**
 * What happens to a player who was offered the resource pack: how long their join waits for an
 * answer, and what is done once they are in the world. The rules only; {@link ResourcePackFeature}
 * does the sending. No Bukkit types, so every case is a unit test.
 *
 * <p>The rule these exist for: <b>with {@code resource-pack.required: true} nobody plays without
 * the pack unless their client tried to load it and could not.</b> Up to 0.20.1 the join waited a
 * fixed minute and then let the player in whatever had happened. A client drops an unanswered
 * prompt when it enters the world, and nothing offered the pack a second time, so a player who
 * took a minute over the prompt played without the pack and was never asked again.
 *
 * <p>What a client can answer, and what is done about it:
 * <ul>
 *   <li><b>Nothing yet.</b> Required: the join waits for as long as the connection is open, as
 *       vanilla does for a server's own required pack (the client keeps answering keep-alives
 *       while its prompt is up, and a dead connection ends the wait). Not required: after
 *       {@link #UNANSWERED_MS} the player is let in and asked again in the world.</li>
 *   <li><b>Accepted, downloading.</b> Required: the join waits. Not required: it waits while
 *       the download makes progress, {@link #STALLED_MS} at most since the last sign of it; the
 *       answer then arrives in the world.</li>
 *   <li><b>Loaded.</b> In, with the pack.</li>
 *   <li><b>Declined.</b> Required: disconnected, with the text a vanilla client shows for it. A
 *       vanilla client has already left by then (its prompt for a required pack offers only
 *       "Proceed" and "Disconnect"); this is for every other client. Not required: in, without
 *       the pack, and not asked again.</li>
 *   <li><b>Failed</b> (the download, or loading it). In, without the pack, required or not, told
 *       once why and that rejoining tries again, and the console says so. Kicking here would
 *       lock every player out whenever the address the pack is downloaded from cannot be reached.</li>
 * </ul>
 * Bedrock players are never offered a Java pack. Through Geyser with neither Geyser nor Floodgate
 * visible to this server they look like Java players; Geyser answers for them at once ("loaded"
 * for a required pack, "declined" for an optional one), so they are never held at the join and
 * never refused.
 */
final class PackOffers {

    /** Not required: how long the join waits for a first answer to the prompt. */
    static final long UNANSWERED_MS = 60_000;
    /** Not required: how long the join waits on a download since its last sign of progress. */
    static final long STALLED_MS = 120_000;

    private PackOffers() {
    }

    /** Where one connection's offer stands. */
    enum State {
        /** Not offered on this connection (or the client dropped the pack since). */
        NONE,
        /** Offered; the client has not said anything. Its prompt is open, or was lost. */
        UNANSWERED,
        /** Accepted; the client is downloading or loading it. */
        IN_PROGRESS,
        LOADED,
        DECLINED,
        /** The client tried and could not: a failed download, an unusable address, a failed load. */
        FAILED
    }

    /** A client's answer; the names are the protocol's (and Adventure's and Bukkit's). */
    enum Answer {
        ACCEPTED, DOWNLOADED, SUCCESSFULLY_LOADED, DECLINED, FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD, DISCARDED;

        /** The answer with this name, or null for one this version does not know. */
        static Answer of(String name) {
            for (Answer answer : values()) {
                if (answer.name().equals(name)) {
                    return answer;
                }
            }
            return null;
        }

        /** Whether the client will say nothing more about this offer. */
        boolean terminal() {
            return this != ACCEPTED && this != DOWNLOADED;
        }

        /** Whether the client tried to get the pack and could not. */
        boolean failed() {
            return this == FAILED_DOWNLOAD || this == INVALID_URL || this == FAILED_RELOAD;
        }
    }

    /** Where the offer stands after this answer. */
    static State after(Answer answer) {
        return switch (answer) {
            case ACCEPTED, DOWNLOADED -> State.IN_PROGRESS;
            case SUCCESSFULLY_LOADED -> State.LOADED;
            case DECLINED -> State.DECLINED;
            case FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD -> State.FAILED;
            case DISCARDED -> State.NONE;
        };
    }

    /** What an answer given at the join does to the record of who has the pack loaded. */
    enum Loaded {
        LOADED,
        NOT_LOADED,
        AS_IT_WAS
    }

    /**
     * An answer given at the join always moves on the offer it answers ({@link #after}), and so
     * ends that connection's wait. The record of who has the pack loaded is another matter: it is
     * kept per player, and a player can have two connections at the join at once (the server only
     * turns a second login away when the first is already in the world). Only the connection that
     * was offered the pack last writes it.
     *
     * @param current the offer answered is still the player's current one
     */
    static Loaded loadedAfter(Answer answer, boolean current) {
        if (!current || !answer.terminal()) {
            return Loaded.AS_IT_WAS;
        }
        return answer == Answer.SUCCESSFULLY_LOADED ? Loaded.LOADED : Loaded.NOT_LOADED;
    }

    /** What the join does next. */
    enum Wait {
        /** Keep the player at the join. */
        WAIT,
        /** Stop waiting: the player goes on into the world (or is already gone). */
        GO_ON,
        /** Disconnect: a required pack was declined. */
        REFUSE
    }

    /**
     * Whether a join that offered the pack keeps waiting.
     *
     * @param required      {@code resource-pack.required}
     * @param connected     the connection is still open
     * @param stillOffered  this very pack is still the one being sent (no reload changed or stopped it)
     * @param sinceOfferMs  how long ago the pack was offered
     * @param sinceAnswerMs how long ago the client last said anything about it
     */
    static Wait whileJoining(State state, boolean required, boolean connected, boolean stillOffered,
                             long sinceOfferMs, long sinceAnswerMs) {
        if (!connected) {
            return Wait.GO_ON;
        }
        switch (state) {
            case DECLINED:
                return required ? Wait.REFUSE : Wait.GO_ON;
            case LOADED, FAILED, NONE:
                return Wait.GO_ON;
            default:
                break;
        }
        if (!stillOffered) {
            return Wait.GO_ON; // whatever is sent now is offered in the world
        }
        if (required) {
            return Wait.WAIT;
        }
        if (state == State.UNANSWERED) {
            return sinceOfferMs >= UNANSWERED_MS ? Wait.GO_ON : Wait.WAIT;
        }
        return sinceAnswerMs >= STALLED_MS ? Wait.GO_ON : Wait.WAIT;
    }

    /** What is done for a player who has just entered the world without (yet) seeing the pack. */
    enum InWorld {
        NOTHING,
        /** Not offered on this connection, or offered a pack that has changed since: offer it. */
        OFFER,
        /** The prompt went unanswered and the client dropped it on entering the world: offer it again. */
        OFFER_AGAIN,
        /** Their client could not load it: tell them, once. */
        TELL_FAILED,
        /** A required pack was declined. */
        REFUSE
    }

    /**
     * @param state     where the offer made at the join stands ({@link State#NONE} when none was made)
     * @param sameOffer the pack offered at the join is still the one being sent
     * @param required  {@code resource-pack.required}
     * @param bedrock   a Bedrock player, who is never sent a Java pack
     * @param sent      the pack is sent to players at all
     */
    static InWorld onJoin(State state, boolean sameOffer, boolean required, boolean bedrock, boolean sent) {
        if (bedrock || !sent) {
            return InWorld.NOTHING;
        }
        if (!sameOffer) {
            return InWorld.OFFER; // a reload changed the pack while they were joining
        }
        return switch (state) {
            case NONE, LOADED -> InWorld.OFFER; // LOADED and still not seeing it: an older build of the pack
            case UNANSWERED -> InWorld.OFFER_AGAIN;
            case IN_PROGRESS -> InWorld.NOTHING; // the answer arrives in the world
            case DECLINED -> required ? InWorld.REFUSE : InWorld.NOTHING;
            case FAILED -> InWorld.TELL_FAILED;
        };
    }

    /** Whether this answer, given in the world, gets the player disconnected. */
    static boolean refuses(Answer answer, boolean required) {
        return required && answer == Answer.DECLINED;
    }
}
