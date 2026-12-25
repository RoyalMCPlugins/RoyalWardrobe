package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileRows;
import com.mystipixel.royalcommon.storage.Tx;
import com.mystipixel.royalwardrobe.storage.RecoveryFile.StoredSlot;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Moves whole wardrobes from one key to another. Rows go as they are, a damaged one included. A worn set's armor
 * is on the player and not here, so its row is only dropped. Both wardrobes get a new version, so a copy another
 * server still has open is not saved over the result.
 */
final class WardrobeRows implements ProfileRows {

    // a stored set: not worn, and not just the name of an empty slot
    private static final String STORED = "active = 0 AND armor <> ''";

    private final WardrobeStorage storage;
    // sets the last move took from a key, for the message about it
    private final Map<ProfileKey, Integer> taken = new ConcurrentHashMap<>();

    WardrobeRows(WardrobeStorage storage) {
        this.storage = storage;
    }

    /** How many sets the last move or delete took from this key; asking forgets it. */
    int takenFrom(ProfileKey key) {
        Integer sets = taken.remove(key);
        return sets == null ? 0 : sets;
    }

    @Override
    public List<String> tables() {
        return List.of("wardrobe_sets", "wardrobe_versions");
    }

    @Override
    public boolean anyProfileRows(Connection c) throws SQLException {
        // by the look of an id: another profile plugin's placeholder may have stored other words
        try (PreparedStatement st = c.prepareStatement(
                "SELECT 1 FROM wardrobe_sets WHERE scope LIKE '________-____-____-____-____________' LIMIT 1");
             ResultSet rs = st.executeQuery()) {
            return rs.next();
        }
    }

    @Override
    public boolean hasRows(Connection c, ProfileKey key) throws SQLException {
        try (PreparedStatement st = c.prepareStatement(
                "SELECT 1 FROM wardrobe_sets WHERE owner = ? AND scope = ? AND " + STORED + " LIMIT 1")) {
            st.setString(1, key.player().toString());
            st.setString(2, key.scope());
            try (ResultSet rs = st.executeQuery()) {
                return rs.next();
            }
        }
    }

    @Override
    public List<UUID> playersWithOldRows(Connection c, int limit) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT DISTINCT owner FROM wardrobe_sets WHERE scope = ? AND "
                + STORED + " ORDER BY owner LIMIT ?")) {
            st.setString(1, WardrobeStorage.PER_PLAYER);
            st.setInt(2, limit);
            try (ResultSet rs = st.executeQuery()) {
                List<UUID> players = new ArrayList<>();
                while (rs.next()) {
                    players.add(UUID.fromString(rs.getString(1)));
                }
                return players;
            }
        }
    }

    @Override
    public void move(Tx tx, ProfileKey from, ProfileKey to, Why why) throws SQLException {
        lock(tx, from, to);
        Connection c = tx.connection();
        String lock = tx.dialect().forUpdate();
        List<StoredSlot> sets = new ArrayList<>();
        for (StoredSlot row : WardrobeStorage.readRows(c, from.player(), from.scope(), lock)) {
            if (row.active() || row.armor() == null || row.armor().isBlank()) {
                WardrobeStorage.deleteRow(c, from.player(), from.scope(), row.idx());
            } else {
                sets.add(row);
            }
        }
        Set<Integer> used = new HashSet<>();
        WardrobeStorage.readRows(c, to.player(), to.scope(), lock).forEach(row -> used.add(row.idx()));
        taken.put(from, sets.size());
        if (why == Why.OLD_DATA || why == Why.HAND_BACK) {
            // the player's own wardrobe: a set keeps its slot when that is free
            for (StoredSlot row : List.copyOf(sets)) {
                if (used.add(row.idx())) {
                    moveRow(c, from, row.idx(), to, row.idx());
                    sets.remove(row);
                }
            }
        }
        int next = 0;
        for (StoredSlot row : sets) {
            while (used.contains(next)) {
                next++;
            }
            if (next >= WardrobeStorage.MAX_SLOTS) {
                throw new SQLException("no free wardrobe slot left for " + to);
            }
            used.add(next);
            moveRow(c, from, row.idx(), to, next);
        }
    }

    @Override
    public void delete(Tx tx, ProfileKey key) throws SQLException {
        lock(tx, key, null);
        try (PreparedStatement st = tx.connection().prepareStatement(
                "DELETE FROM wardrobe_sets WHERE owner = ? AND scope = ?")) {
            st.setString(1, key.player().toString());
            st.setString(2, key.scope());
            taken.put(key, st.executeUpdate());
        }
    }

    @Override
    public boolean openElsewhere(UUID player) throws SQLException {
        return storage.openElsewhere(player);
    }

    // in a fixed order, so two servers moving at once can't lock each other out
    private void lock(Tx tx, ProfileKey from, ProfileKey to) throws SQLException {
        List<ProfileKey> keys = new ArrayList<>(to == null ? List.of(from) : List.of(from, to));
        if (to != null && storage.openElsewhere(to.player())) {
            // that server's copy would go stale, and gear taken out of a stale copy stays stored as well
            throw new NotYetException("the wardrobe of " + to.player() + " is still open on another server");
        }
        keys.sort(Comparator.comparing(ProfileKey::toString));
        for (ProfileKey key : keys) {
            storage.beforeMove(key);
            WardrobeStorage.raiseVersion(tx, key.player(), key.scope());
        }
    }

    private static void moveRow(Connection c, ProfileKey from, int idx, ProfileKey to, int newIdx) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("UPDATE wardrobe_sets SET owner = ?, scope = ?, idx = ?"
                + " WHERE owner = ? AND scope = ? AND idx = ?")) {
            st.setString(1, to.player().toString());
            st.setString(2, to.scope());
            st.setInt(3, newIdx);
            st.setString(4, from.player().toString());
            st.setString(5, from.scope());
            st.setInt(6, idx);
            st.executeUpdate();
        }
    }
}
