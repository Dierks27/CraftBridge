package com.dierks.craftbridge.pack;

import com.dierks.craftbridge.pack.PackOffers.Answer;
import com.dierks.craftbridge.pack.PackOffers.InWorld;
import com.dierks.craftbridge.pack.PackOffers.State;
import com.dierks.craftbridge.pack.PackOffers.Wait;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who is kept at the join, who is let in and what happens to them there, for a required and an
 * optional pack. The times are passed in, so a five-minute wait is a number, not a sleep.
 */
class PackOffersTest {

    private static final boolean REQUIRED = true;
    private static final boolean OPTIONAL = false;
    private static final long MINUTE = 60_000;

    /** The join's decision for a connection that is open and still offered the same pack. */
    private static Wait joining(State state, boolean required, long sinceOffer, long sinceAnswer) {
        return PackOffers.whileJoining(state, required, true, true, sinceOffer, sinceAnswer);
    }

    /** What is done in the world for a Java player while the same pack is still being sent. */
    private static InWorld inWorld(State state, boolean required) {
        return PackOffers.onJoin(state, true, required, false, true);
    }

    // ---- the report: "the prompt sat unanswered for about 60 seconds ... entered the world with no pack" ----

    @Test
    void aRequiredPackKeepsAnUnansweredJoinWaitingHoweverLongItTakes() {
        assertEquals(Wait.WAIT, joining(State.UNANSWERED, REQUIRED, 1_000, 1_000));
        assertEquals(Wait.WAIT, joining(State.UNANSWERED, REQUIRED, MINUTE, MINUTE),
                "0.20.1 let the player in here, without the pack and without a second prompt");
        assertEquals(Wait.WAIT, joining(State.UNANSWERED, REQUIRED, 30 * MINUTE, 30 * MINUTE));
    }

    @Test
    void anOptionalPackLetsAnUnansweredJoinInAfterAMinuteAndAsksAgainInTheWorld() {
        assertEquals(Wait.WAIT, joining(State.UNANSWERED, OPTIONAL, MINUTE - 1, MINUTE - 1));
        assertEquals(Wait.GO_ON, joining(State.UNANSWERED, OPTIONAL, MINUTE, MINUTE));
        assertEquals(InWorld.OFFER_AGAIN, inWorld(State.UNANSWERED, OPTIONAL),
                "the client dropped the prompt on entering the world; without this nobody ever asked again");
    }

    @Test
    void nobodyEntersTheWorldUnansweredAndUnasked() {
        // Whatever let an unanswered offer through (a reload ends a required wait), the world offers it.
        for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
            assertEquals(InWorld.OFFER_AGAIN, inWorld(State.UNANSWERED, required));
            assertEquals(InWorld.OFFER, inWorld(State.NONE, required), "never offered while joining");
            assertEquals(InWorld.OFFER, PackOffers.onJoin(State.UNANSWERED, false, required, false, true),
                    "the pack changed while they were joining");
            assertEquals(InWorld.OFFER, PackOffers.onJoin(State.IN_PROGRESS, false, required, false, true));
            assertEquals(InWorld.OFFER, PackOffers.onJoin(State.LOADED, false, required, false, true),
                    "they loaded a pack that has been rebuilt since");
        }
    }

    // ---- accepted, downloading ----------------------------------------------------------------

    @Test
    void aDownloadIsWaitedForWhileItMakesProgress() {
        assertEquals(State.IN_PROGRESS, PackOffers.after(Answer.ACCEPTED));
        assertEquals(State.IN_PROGRESS, PackOffers.after(Answer.DOWNLOADED));
        // Accepted after 50 seconds at the prompt: the minute for a first answer no longer counts.
        assertEquals(Wait.WAIT, joining(State.IN_PROGRESS, OPTIONAL, 3 * MINUTE, 10_000));
        assertEquals(Wait.WAIT, joining(State.IN_PROGRESS, OPTIONAL, 3 * MINUTE, PackOffers.STALLED_MS - 1));
        assertEquals(Wait.GO_ON, joining(State.IN_PROGRESS, OPTIONAL, 3 * MINUTE, PackOffers.STALLED_MS),
                "an optional pack does not hold a player for ever on a download that stopped");
        assertEquals(InWorld.NOTHING, inWorld(State.IN_PROGRESS, OPTIONAL), "the answer arrives in the world");
    }

    @Test
    void aRequiredPacksDownloadIsWaitedForUntilItEndsOneWayOrTheOther() {
        assertEquals(Wait.WAIT, joining(State.IN_PROGRESS, REQUIRED, 30 * MINUTE, 20 * MINUTE));
        assertEquals(Wait.GO_ON, joining(State.LOADED, REQUIRED, 30 * MINUTE, 0));
        assertEquals(Wait.GO_ON, joining(State.FAILED, REQUIRED, 30 * MINUTE, 0));
    }

    // ---- the answers --------------------------------------------------------------------------

    @Test
    void loadedGoesStraightIn() {
        assertEquals(State.LOADED, PackOffers.after(Answer.SUCCESSFULLY_LOADED));
        for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
            assertEquals(Wait.GO_ON, joining(State.LOADED, required, 500, 0));
        }
    }

    @Test
    void decliningARequiredPackIsRefusedAtTheJoinAndInTheWorld() {
        assertEquals(State.DECLINED, PackOffers.after(Answer.DECLINED));
        assertEquals(Wait.REFUSE, joining(State.DECLINED, REQUIRED, 500, 0));
        assertEquals(InWorld.REFUSE, inWorld(State.DECLINED, REQUIRED), "should the disconnect at the join not have taken");
        assertTrue(PackOffers.refuses(Answer.DECLINED, REQUIRED), "declined at a prompt put up in the world");
    }

    @Test
    void decliningAnOptionalPackIsLetInAndNotAskedAgain() {
        assertEquals(Wait.GO_ON, joining(State.DECLINED, OPTIONAL, 500, 0));
        assertEquals(InWorld.NOTHING, inWorld(State.DECLINED, OPTIONAL));
        assertFalse(PackOffers.refuses(Answer.DECLINED, OPTIONAL));
    }

    @Test
    void aClientThatCouldNotLoadThePackIsLetInAndToldRequiredOrNot() {
        for (Answer answer : new Answer[]{Answer.FAILED_DOWNLOAD, Answer.INVALID_URL, Answer.FAILED_RELOAD}) {
            assertTrue(answer.failed(), answer.name());
            assertTrue(answer.terminal(), answer.name());
            assertEquals(State.FAILED, PackOffers.after(answer), answer.name());
            for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
                assertFalse(PackOffers.refuses(answer, required),
                        "a pack address that is down must not lock every player out");
            }
        }
        for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
            assertEquals(Wait.GO_ON, joining(State.FAILED, required, 500, 0));
            assertEquals(InWorld.TELL_FAILED, inWorld(State.FAILED, required), "told why, and not asked in a loop");
        }
    }

    @Test
    void aDroppedPackIsNoAnswerToAPrompt() {
        assertEquals(State.NONE, PackOffers.after(Answer.DISCARDED));
        assertTrue(Answer.DISCARDED.terminal());
        assertFalse(Answer.DISCARDED.failed());
        assertFalse(PackOffers.refuses(Answer.DISCARDED, REQUIRED));
        assertEquals(Wait.GO_ON, joining(State.NONE, REQUIRED, 500, 0));
    }

    @Test
    void onlyTheLastWordEndsTheWait() {
        assertFalse(Answer.ACCEPTED.terminal());
        assertFalse(Answer.DOWNLOADED.terminal());
        for (Answer answer : Answer.values()) {
            if (answer != Answer.ACCEPTED && answer != Answer.DOWNLOADED) {
                assertTrue(answer.terminal(), answer.name());
                assertNotEquals(State.IN_PROGRESS, PackOffers.after(answer), answer.name());
                assertNotEquals(State.UNANSWERED, PackOffers.after(answer), answer.name());
            }
        }
    }

    @Test
    void everyStatusTheProtocolHasIsKnownByName() {
        // The names Adventure's ResourcePackStatus and Bukkit's PlayerResourcePackStatusEvent.Status share.
        for (String name : new String[]{"ACCEPTED", "DOWNLOADED", "SUCCESSFULLY_LOADED", "DECLINED", "FAILED_DOWNLOAD",
                "INVALID_URL", "FAILED_RELOAD", "DISCARDED"}) {
            assertEquals(name, PackOffers.Answer.of(name).name());
        }
        for (net.kyori.adventure.resource.ResourcePackStatus status : net.kyori.adventure.resource.ResourcePackStatus.values()) {
            assertEquals(status.intermediate(), !Answer.of(status.name()).terminal(), status.name());
        }
        for (org.bukkit.event.player.PlayerResourcePackStatusEvent.Status status
                : org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.values()) {
            assertEquals(status.name(), Answer.of(status.name()).name());
        }
        assertNull(Answer.of("SOMETHING_NEWER"), "a status from a newer game is ignored, not guessed at");
    }

    // ---- the wait ends for other reasons ------------------------------------------------------

    @Test
    void aClosedConnectionEndsTheWait() {
        for (State state : State.values()) {
            for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
                assertEquals(Wait.GO_ON, PackOffers.whileJoining(state, required, false, true, 500, 500),
                        state + ": nobody is left to wait for");
            }
        }
    }

    @Test
    void aReloadThatChangesOrStopsThePackEndsTheWaitAndTheWorldOffersWhatIsSentNow() {
        assertEquals(Wait.GO_ON, PackOffers.whileJoining(State.UNANSWERED, REQUIRED, true, false, 500, 500));
        assertEquals(Wait.GO_ON, PackOffers.whileJoining(State.IN_PROGRESS, REQUIRED, true, false, 500, 500));
        assertEquals(Wait.REFUSE, PackOffers.whileJoining(State.DECLINED, REQUIRED, true, false, 500, 0),
                "a decline is a decline whatever happened to the pack since");
        assertEquals(InWorld.OFFER, PackOffers.onJoin(State.UNANSWERED, false, REQUIRED, false, true));
        assertEquals(InWorld.NOTHING, PackOffers.onJoin(State.UNANSWERED, false, REQUIRED, false, false),
                "the pack is not sent any more");
    }

    // ---- two connections of one player at the join ---------------------------------------------

    /**
     * The server turns a second login away only when the first is already in the world, so one
     * account can be at the join twice. The second takes over the player's place in what is kept
     * per player; the first is still at its prompt, and its join waits on its own answer alone.
     */
    @Test
    void anAnswerEndsTheWaitOfTheConnectionThatGaveItEvenWhenANewerOneHasTakenItsPlace() {
        boolean current = false;
        for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
            State first = State.UNANSWERED;
            assertEquals(Wait.WAIT, joining(first, required, 5_000, 5_000));
            for (Answer answer : new Answer[]{Answer.ACCEPTED, Answer.DOWNLOADED, Answer.SUCCESSFULLY_LOADED}) {
                first = PackOffers.after(answer);
                assertEquals(PackOffers.Loaded.AS_IT_WAS, PackOffers.loadedAfter(answer, current),
                        "what is kept for the player is the newer connection's to write");
            }
            assertEquals(Wait.GO_ON, joining(first, required, 20_000, 0),
                    "pressed Proceed and loaded the pack: in, not held at the join for ever");
        }
        assertEquals(Wait.REFUSE, joining(PackOffers.after(Answer.DECLINED), REQUIRED, 20_000, 0));
        assertEquals(PackOffers.Loaded.AS_IT_WAS, PackOffers.loadedAfter(Answer.DECLINED, current));
        assertEquals(PackOffers.Loaded.AS_IT_WAS, PackOffers.loadedAfter(Answer.FAILED_DOWNLOAD, current));
    }

    @Test
    void thePlayersCurrentConnectionSaysWhetherTheyHaveThePack() {
        boolean current = true;
        assertEquals(PackOffers.Loaded.LOADED, PackOffers.loadedAfter(Answer.SUCCESSFULLY_LOADED, current));
        assertEquals(PackOffers.Loaded.AS_IT_WAS, PackOffers.loadedAfter(Answer.ACCEPTED, current), "still on its way");
        assertEquals(PackOffers.Loaded.AS_IT_WAS, PackOffers.loadedAfter(Answer.DOWNLOADED, current));
        for (Answer answer : new Answer[]{Answer.DECLINED, Answer.FAILED_DOWNLOAD, Answer.INVALID_URL,
                Answer.FAILED_RELOAD, Answer.DISCARDED}) {
            assertEquals(PackOffers.Loaded.NOT_LOADED, PackOffers.loadedAfter(answer, current), answer.name());
        }
    }

    // ---- Bedrock ------------------------------------------------------------------------------

    @Test
    void aBedrockPlayerIsNeverOfferedTheJavaPackInTheWorld() {
        for (State state : State.values()) {
            for (boolean required : new boolean[]{REQUIRED, OPTIONAL}) {
                assertEquals(InWorld.NOTHING, PackOffers.onJoin(state, true, required, true, true), state.name());
            }
        }
    }

    @Test
    void aBedrockPlayerThisServerCannotTellFromJavaIsNeitherHeldNorRefused() {
        // Geyser answers a pack for its player at once: accepted, downloaded, loaded for a required
        // one, declined for an optional one. Either way the join goes straight on.
        State required = State.UNANSWERED;
        for (Answer answer : new Answer[]{Answer.ACCEPTED, Answer.DOWNLOADED, Answer.SUCCESSFULLY_LOADED}) {
            required = PackOffers.after(answer);
            assertFalse(PackOffers.refuses(answer, REQUIRED));
        }
        assertEquals(Wait.GO_ON, joining(required, REQUIRED, 5, 0));
        State optional = PackOffers.after(Answer.DECLINED);
        assertEquals(Wait.GO_ON, joining(optional, OPTIONAL, 5, 0));
        assertEquals(InWorld.NOTHING, inWorld(optional, OPTIONAL));
    }
}
