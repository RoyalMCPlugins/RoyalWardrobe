package com.mystipixel.royalwardrobe.gui;

import com.mystipixel.royalwardrobe.gui.WardrobeSessions.LoadFailure;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// A load finishes a tick or more after the request that started it; these are the checks made again then.
class LoadStalenessTest {

    @Test
    void unchangedStateRunsTheRequest() {
        assertNull(WardrobeSessions.staleReason("profile-a", "profile-a", false, false));
    }

    @Test
    void profileSwitchedWhileLoadingIsRefused() {
        // /wardrobe equip then /is profile switch in the same tick: the normal profile's set must not
        // land on the Ironman profile's body
        assertEquals(LoadFailure.PROFILE_CHANGED,
                WardrobeSessions.staleReason("normal", "ironman", false, false));
        assertEquals(LoadFailure.PROFILE_CHANGED,
                WardrobeSessions.staleReason("normal", null, false, false), "Between profiles");
    }

    @Test
    void writeThatFailedBeforeTheLoadIsRefused() {
        assertEquals(LoadFailure.SAVE_PENDING, WardrobeSessions.staleReason("p", "p", true, false));
    }

    @Test
    void deadPlayerIsRefused() {
        assertEquals(LoadFailure.DEAD, WardrobeSessions.staleReason("p", "p", false, true));
    }

    @Test
    void profileChangeWinsOverTheOtherReasons() {
        // only a profile change or a failed write throws the loaded copy away
        assertEquals(LoadFailure.PROFILE_CHANGED, WardrobeSessions.staleReason("a", "b", true, true));
        assertEquals(LoadFailure.SAVE_PENDING, WardrobeSessions.staleReason("a", "a", true, true));
    }
}
