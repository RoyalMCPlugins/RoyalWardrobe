package com.mystipixel.royalwardrobe.storage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Every slot write handed to the writer thread and not yet in the table, newest state per slot. This is
 * what a shutdown during a database outage would lose, so {@link RecoveryFile} stores it. Thread-safe:
 * the main thread queues, the writer thread settles.
 */
final class UnsavedWrites {

    record Key(UUID owner, String scope) {
    }

    /**
     * One wardrobe's unsaved slots.
     *
     * @param version     the table's version the slots were changed from
     * @param playerSaved whether the player's own save is known to hold their side of the change
     */
    record Pending(Key key, long version, boolean playerSaved, List<WardrobeStorage.SlotWrite> writes) {
    }

    private static final class Entry {
        private final Map<Integer, WardrobeStorage.SlotWrite> slots = new TreeMap<>();
        // submit times of the writes still in the queue, oldest first
        private final Deque<Long> inFlight = new ArrayDeque<>();
        private boolean failed;
        private long changes;
        private long savedChanges = -1;
    }

    // shared and never restarted, so a late player save can't be taken for one of a newer change
    private long changeCount;
    private final Map<Key, Entry> entries = new HashMap<>();

    /** @param retry the same state again, so a player save already confirmed for it still counts */
    synchronized void queued(Key key, List<WardrobeStorage.SlotWrite> writes, boolean retry, long now) {
        Entry entry = entries.computeIfAbsent(key, k -> new Entry());
        writes.forEach(write -> entry.slots.put(write.idx(), write));
        entry.inFlight.add(now);
        if (!retry) {
            entry.changes = ++changeCount;
        }
    }

    /** These writes are in the table, or were refused for good. Returns whether the wardrobe had failed before. */
    synchronized boolean settled(Key key, List<WardrobeStorage.SlotWrite> writes) {
        Entry entry = entries.get(key);
        if (entry == null) {
            return false;
        }
        entry.inFlight.poll();
        // by identity: a newer write for the same slot is still on its way
        writes.forEach(write -> entry.slots.computeIfPresent(write.idx(), (i, held) -> held == write ? null : held));
        boolean failed = entry.failed;
        if (entry.slots.isEmpty()) {
            entries.remove(key);
        }
        return failed;
    }

    synchronized void failed(Key key) {
        Entry entry = entries.get(key);
        if (entry != null) {
            entry.inFlight.poll();
            entry.failed = true;
        }
    }

    /** Whether a write for this wardrobe has waited longer than {@code millis} for the database. */
    synchronized boolean waitingLongerThan(Key key, long millis, long now) {
        Entry entry = entries.get(key);
        return entry != null && !entry.inFlight.isEmpty()
                && now - entry.inFlight.peek() > TimeUnit.MILLISECONDS.toNanos(millis);
    }

    /** The wardrobe's state right now, to pass to {@link #playerSaved} once the player's save is written. */
    synchronized long mark(Key key) {
        Entry entry = entries.get(key);
        return entry == null ? -1 : entry.changes;
    }

    /** The player's own save, taken at {@code mark}, is written. Returns whether that is news. */
    synchronized boolean playerSaved(Key key, long mark) {
        Entry entry = entries.get(key);
        if (entry == null || mark <= entry.savedChanges) {
            return false;
        }
        entry.savedChanges = mark;
        return true;
    }

    /** Whether there are unsaved changes the player's own save is not known to hold. */
    synchronized boolean needsPlayerSave(Key key) {
        Entry entry = entries.get(key);
        return entry != null && entry.savedChanges != entry.changes;
    }

    /** Wardrobes with a write the database would not take, still being retried. */
    synchronized int failedCount() {
        return (int) entries.values().stream().filter(entry -> entry.failed).count();
    }

    synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * @param everything          include writes that are only waiting, not failed yet (a shutdown)
     * @param playersAlwaysSaved the server itself saves every player file, so no confirmation is needed
     */
    synchronized List<Pending> pending(Map<Key, Long> versions, boolean everything, boolean playersAlwaysSaved) {
        List<Pending> out = new ArrayList<>();
        entries.forEach((key, entry) -> {
            Long version = versions.get(key);
            if (version != null && (everything || entry.failed)) {
                out.add(new Pending(key, version, playersAlwaysSaved || entry.savedChanges == entry.changes,
                        List.copyOf(entry.slots.values())));
            }
        });
        return out;
    }
}
