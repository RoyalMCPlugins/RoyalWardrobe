package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnsavedWritesTest {

    private static final UnsavedWrites.Key KEY = new UnsavedWrites.Key(UUID.randomUUID(), "default");

    private final UnsavedWrites writes = new UnsavedWrites();

    @Test
    void aSettledWriteLeavesTheNewerOneForTheSameSlot() {
        var older = slot(0, "older");
        var newer = slot(0, "newer");
        writes.queued(KEY, older, false, 0);
        writes.queued(KEY, newer, false, 0);
        writes.settled(KEY, older);
        assertEquals(newer, pending(true).getFirst().writes());
        writes.settled(KEY, newer);
        assertTrue(writes.isEmpty());
    }

    @Test
    void onlyAPlayerSaveTakenAfterTheLastChangeCounts() {
        writes.queued(KEY, slot(0, "first"), false, 0);
        writes.failed(KEY);
        long mark = writes.mark(KEY);
        writes.queued(KEY, slot(1, "second"), false, 0);
        writes.failed(KEY);

        assertTrue(writes.playerSaved(KEY, mark));
        assertFalse(pending(false).getFirst().playerSaved());
        assertTrue(writes.needsPlayerSave(KEY));
        writes.playerSaved(KEY, writes.mark(KEY));
        assertTrue(pending(false).getFirst().playerSaved());
    }

    @Test
    void aRetryKeepsTheConfirmedPlayerSave() {
        var change = slot(0, "set");
        writes.queued(KEY, change, false, 0);
        writes.failed(KEY);
        writes.playerSaved(KEY, writes.mark(KEY));
        writes.queued(KEY, change, true, 0);
        writes.failed(KEY);
        assertTrue(pending(false).getFirst().playerSaved());
    }

    @Test
    void aLatePlayerSaveDoesNotConfirmANewerChange() {
        var first = slot(0, "first");
        writes.queued(KEY, first, false, 0);
        long mark = writes.mark(KEY);
        writes.settled(KEY, first);
        writes.queued(KEY, slot(0, "second"), false, 0);
        writes.failed(KEY);
        writes.playerSaved(KEY, mark);
        assertFalse(pending(false).getFirst().playerSaved());
    }

    @Test
    void aWriteStuckOnTheDatabaseCountsAsSlowUntilItEnds() {
        long now = TimeUnit.SECONDS.toNanos(10);
        writes.queued(KEY, slot(0, "set"), false, now);
        assertFalse(writes.waitingLongerThan(KEY, 3000, now + TimeUnit.SECONDS.toNanos(2)));
        assertTrue(writes.waitingLongerThan(KEY, 3000, now + TimeUnit.SECONDS.toNanos(4)));
        writes.failed(KEY);
        assertFalse(writes.waitingLongerThan(KEY, 3000, now + TimeUnit.SECONDS.toNanos(4)));
    }

    private List<UnsavedWrites.Pending> pending(boolean everything) {
        return writes.pending(Map.of(KEY, 1L), everything, false);
    }

    private static List<WardrobeStorage.SlotWrite> slot(int idx, String name) {
        return List.of(new WardrobeStorage.SlotWrite(idx, ArmorSet.empty(), 0, false, name));
    }
}
