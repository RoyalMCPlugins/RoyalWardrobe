package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalcommon.config.DataFile;
import com.mystipixel.royalwardrobe.storage.RecoveryFile.Move;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage.SaveResult;
import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What happens to wardrobe changes the database would not take, and to wardrobes whose profile changed hands. */
class WardrobeRecoveryTest {

    private static final String SCOPE = "default";

    private final UUID owner = UUID.randomUUID();

    @TempDir
    Path dir;

    private WardrobeStorage storage;

    @AfterEach
    void close() {
        if (storage != null) {
            storage.shutdown(true);
        }
    }

    @Test
    void aChangeTheDatabaseRefusedIsStoredAtTheNextStart() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        breakTable();
        assertEquals(SaveResult.FAILED, save("kept"));
        stop(true);
        assertTrue(Files.exists(recoveryFile()));

        repairTable();
        start();
        assertEquals("kept", storage.load(owner, SCOPE, 3).name(0));
        assertFalse(Files.exists(recoveryFile()));
    }

    @Test
    void aChangeWithoutTheMatchingPlayerSaveIsNotStored() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        breakTable();
        save("lost with the player's save");
        stop(false);

        repairTable();
        start();
        assertNull(storage.load(owner, SCOPE, 3).name(0));
    }

    @Test
    void aConfirmedPlayerSaveMakesTheChangeStorableAfterACrash() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        breakTable();
        save("kept");
        storage.playerSave(owner, SCOPE).run();
        stop(false);

        repairTable();
        start();
        assertEquals("kept", storage.load(owner, SCOPE, 3).name(0));
    }

    @Test
    void aChangeIsNotStoredOverANewerWardrobe() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        breakTable();
        save("old");
        stop(true);

        repairTable();
        sql("INSERT INTO wardrobe_versions VALUES ('" + owner + "', '" + SCOPE + "', 7)");
        start();
        assertNull(storage.load(owner, SCOPE, 3).name(0));
        assertFalse(Files.exists(recoveryFile()));      // no gear in it, so nothing to hold
    }

    @Test
    void aRetryThatLandsClearsTheRecoveryFile() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        breakTable();
        save("kept");
        assertTrue(Files.exists(recoveryFile()));
        repairTable();
        assertEquals(SaveResult.SAVED, save("kept"));
        assertFalse(Files.exists(recoveryFile()));
    }

    @Test
    void heldGearIsHandedOutOnceAcrossRestarts() throws Exception {
        RecoveryFile file = new RecoveryFile(DataFile.of(dir.toFile(), RecoveryFile.NAME));
        file.load();
        file.hold(owner, SCOPE, List.of(new RecoveryFile.StoredSlot(0, "ARMOR", 0, false, null),
                new RecoveryFile.StoredSlot(1, "", 0, false, "no gear")), RecoveryFile.Reason.CONFLICT, 3, 5);
        file = new RecoveryFile(DataFile.of(dir.toFile(), RecoveryFile.NAME));
        file.load();
        assertEquals(1, file.held().size());
        assertEquals("ARMOR", file.takeHeld(file.held().getFirst().id()).armor());
        assertFalse(Files.exists(recoveryFile()));
    }

    @Test
    void aLaterRefusedClickReplacesTheHeldGearOfTheEarlierOne() throws Exception {
        RecoveryFile file = new RecoveryFile(DataFile.of(dir.toFile(), RecoveryFile.NAME));
        file.load();
        file.hold(owner, SCOPE, gear("HELMET"), RecoveryFile.Reason.CONFLICT, 3, 5);
        file.hold(owner, SCOPE, gear("HELMET AND CHEST"), RecoveryFile.Reason.CONFLICT, 3, 6);
        file.hold(owner, SCOPE, gear("ANOTHER DAY"), RecoveryFile.Reason.CONFLICT, 8, 7);
        assertEquals(List.of("HELMET AND CHEST", "ANOTHER DAY"),
                file.held().stream().map(RecoveryFile.Held::armor).toList());
        file.hold(owner, SCOPE, gear(""), RecoveryFile.Reason.CONFLICT, 8, 8);
        assertEquals(1, file.held().size());
    }

    @Test
    void gearTheWardrobeStillHasIsNotHeld() throws Exception {
        start();
        row(SCOPE, 0, "SAME", 0);
        row(SCOPE, 1, "OTHER", 0);
        stop(true);
        RecoveryFile file = new RecoveryFile(DataFile.of(dir.toFile(), RecoveryFile.NAME));
        file.load();
        file.replaceUnsaved(List.of(new RecoveryFile.Unsaved(owner, SCOPE, 0, false, List.of(
                gear("SAME").getFirst(), new RecoveryFile.StoredSlot(1, "GONE", 0, false, null)))));
        start();
        assertEquals(List.of("GONE"), storage.recovery().held().stream().map(RecoveryFile.Held::armor).toList());
    }

    @Test
    void aSetMovedBetweenSlotsIsNotHeldWhileTheWardrobeStillHasIt() throws Exception {
        start();
        row(SCOPE, 0, "MOVED", 0);
        row(SCOPE, 5, "PLAIN", 0);
        stop(true);
        RecoveryFile file = new RecoveryFile(DataFile.of(dir.toFile(), RecoveryFile.NAME));
        file.load();
        file.replaceUnsaved(List.of(new RecoveryFile.Unsaved(owner, SCOPE, 0, false, List.of(
                new RecoveryFile.StoredSlot(0, "", 0, false, null),
                new RecoveryFile.StoredSlot(1, "MOVED", 0, false, null),
                // the same armor in a slot this change never touched is another set
                new RecoveryFile.StoredSlot(2, "PLAIN", 0, false, null)))));
        start();
        assertEquals(List.of("PLAIN"), storage.recovery().held().stream().map(RecoveryFile.Held::armor).toList());
    }

    @Test
    void aDamagedSlotIsClearedWithACopyButNotWhileAChangeIsUnsaved() throws Exception {
        start();
        row(SCOPE, 2, "not armor", 0);
        assertTrue(storage.load(owner, SCOPE, 3).isCorrupt(2));
        breakTable();
        save("unsaved");
        repairTable();
        assertEquals(WardrobeStorage.ClearOutcome.BUSY, storage.clearDamaged(owner, SCOPE, 2).outcome());
        save("unsaved");
        storage.settled(owner, SCOPE);
        WardrobeStorage.Cleared cleared = storage.clearDamaged(owner, SCOPE, 2);
        assertEquals(WardrobeStorage.ClearOutcome.CLEARED, cleared.outcome());
        assertEquals("not armor", Files.readString(dir.resolve(cleared.file())));
        assertFalse(storage.load(owner, SCOPE, 3).isCorrupt(2));
        assertEquals("unsaved", storage.load(owner, SCOPE, 3).name(0));
        assertEquals(WardrobeStorage.ClearOutcome.NOT_DAMAGED, storage.clearDamaged(owner, SCOPE, 0).outcome());
    }

    @Test
    void aSaveContinuesFromAnEarlierOneWhoseAnswerWasLost() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        // fails at the row write, so storage can't tell whether it got in
        sql("CREATE TRIGGER refuse BEFORE INSERT ON wardrobe_sets BEGIN SELECT RAISE(ABORT, 'no'); END");
        assertEquals(SaveResult.FAILED, storage.saveAll(owner, SCOPE, slot("first")));
        sql("DROP TRIGGER refuse");
        // it did get in
        sql("INSERT INTO wardrobe_sets (owner, scope, idx, armor, set_name) VALUES ('" + owner + "', '" + SCOPE
                + "', 0, '', 'first')");
        sql("INSERT OR REPLACE INTO wardrobe_versions VALUES ('" + owner + "', '" + SCOPE + "', 1)");
        assertEquals(SaveResult.SAVED, storage.saveAll(owner, SCOPE, slot("second")));
        assertEquals("second", storage.load(owner, SCOPE, 3).name(0));
    }

    @Test
    void aPlayerSaveConfirmedAfterTheStopKeepsTheOtherWardrobes() throws Exception {
        start();
        UUID other = UUID.randomUUID();
        storage.load(owner, SCOPE, 3);
        storage.load(other, SCOPE, 3);
        breakTable();
        save("kept");
        CompletableFuture<SaveResult> done = new CompletableFuture<>();
        storage.save(other, SCOPE, slot("also kept"), WardrobeStorage.Change.GEAR, done::complete);
        done.get(10, TimeUnit.SECONDS);
        Runnable confirmed = storage.playerSave(owner, SCOPE);
        stop(false);
        confirmed.run();

        repairTable();
        start();
        assertEquals("kept", storage.load(owner, SCOPE, 3).name(0));
        assertNull(storage.load(other, SCOPE, 3).name(0));
    }

    @Test
    void anInterruptedThreadStillWritesTheRecoveryFile() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        breakTable();
        save("kept");
        Files.delete(recoveryFile());
        Thread.currentThread().interrupt();
        storage.playerSave(owner, SCOPE).run();
        assertTrue(Thread.interrupted());        // still set for whoever sent it
        assertTrue(Files.exists(recoveryFile()));
    }

    @Test
    void aStopWhileTheDatabaseIsLockedKeepsTheChangeForALateConfirmation() throws Exception {
        start();
        storage.load(owner, SCOPE, 3);
        WardrobeStorage stopped = storage;
        try (Connection lock = open(); Statement st = lock.createStatement()) {
            st.execute("BEGIN IMMEDIATE");
            storage.save(owner, SCOPE, slot("kept"), WardrobeStorage.Change.GEAR, result -> { });
            Runnable saved = storage.playerSave(owner, SCOPE);
            CompletableFuture<Void> stop = CompletableFuture.runAsync(() -> stopped.shutdown(false));
            // on disk long before the database has given up, in case the server is killed meanwhile
            for (int i = 0; i < 40 && !Files.exists(recoveryFile()); i++) {
                Thread.sleep(100);
            }
            assertFalse(stop.isDone());
            assertTrue(Files.readString(recoveryFile()).contains("player-saved: false"));
            stop.get(25, TimeUnit.SECONDS);
            assertTrue(Thread.getAllStackTraces().keySet().stream()
                    .noneMatch(t -> t.isAlive() && t.getName().equals("RoyalWardrobe-writer")));
            saved.run();                         // RoyalSkyblock stops after this plugin
            assertTrue(Files.readString(recoveryFile()).contains("player-saved: true"));
            st.execute("ROLLBACK");
        }
        storage = null;
        start();
        assertEquals("kept", storage.load(owner, SCOPE, 3).name(0));
    }

    @Test
    void aStartWaitsForADatabaseLockedForAWhile() throws Exception {
        start();
        stop(true);
        try (Connection lock = open(); Statement st = lock.createStatement()) {
            st.execute("BEGIN IMMEDIATE");
            CompletableFuture<Void> unlock = CompletableFuture.runAsync(() -> {
                try {
                    st.execute("ROLLBACK");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }, CompletableFuture.delayedExecutor(12, TimeUnit.SECONDS));
            start();
            unlock.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aMovedWardrobeKeepsWhatTheTargetHadAndLeavesTheWornSetOut() throws Exception {
        start();
        row("left", 0, "WORN", 1);
        row("left", 1, "ONE", 0);
        row("left", 4, "TWO", 0);
        row("kept", 0, "OWN", 0);
        List<Integer> moved = move(new Move(owner, "left", owner, "kept"));

        assertEquals(List.of(2), moved);
        assertEquals(List.of("0 OWN", "1 ONE", "2 TWO"), rows("kept"));
        assertEquals(List.of(), rows("left"));
        // the event may come again
        assertEquals(List.of(0), move(new Move(owner, "left", owner, "kept")));
        assertEquals(List.of("0 OWN", "1 ONE", "2 TWO"), rows("kept"));
    }

    @Test
    void aCopyLoadedBeforeAMoveIsNotSavedOverIt() throws Exception {
        start();
        storage.load(owner, "kept", 3);
        row("left", 0, "ONE", 0);
        move(new Move(owner, "left", owner, "kept"));
        assertEquals(SaveResult.CONFLICT, storage.saveAll(owner, "kept", slot("stale")));
    }

    @Test
    void aMoveWaitsForTheDatabaseAcrossARestart() throws Exception {
        start();
        row("left", 0, "ONE", 0);
        breakTable();
        assertEquals(List.of(), move(new Move(owner, "left", owner, "kept")));
        stop(true);
        repairTable();
        start();
        assertEquals(List.of("0 ONE"), rows("kept"));
        assertTrue(storage.moves().isEmpty());
    }

    @Test
    void aForfeitedWardrobeIsDeleted() throws Exception {
        start();
        row("left", 0, "ONE", 0);
        row("kept", 0, "OWN", 0);
        move(new Move(owner, "left", null, null));
        assertEquals(List.of(), rows("left"));
        assertEquals(List.of("0 OWN"), rows("kept"));
    }

    @Test
    void networkTimeoutsAreAddedUnlessTheAdminSetTheirOwn() {
        YamlConfiguration storage = new YamlConfiguration();
        storage.set("mysql.host", "db");
        storage.set("mysql.properties", "useSSL=true&socketTimeout=9");
        var with = WardrobeStorage.withTimeouts(storage);
        assertEquals("useSSL=true&socketTimeout=9&connectTimeout=5000", with.getString("mysql.properties"));
        assertEquals("db", with.getString("mysql.host"));
        assertEquals("useSSL=true&socketTimeout=9", storage.getString("mysql.properties"));
    }

    private void start() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "SQLITE");
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("wardrobe-recovery-test"));
        storage = new WardrobeStorage(plugin);
        assertTrue(storage.connect());
    }

    private void stop(boolean playersSaved) {
        storage.shutdown(playersSaved);
        storage = null;
    }

    private SaveResult save(String name) throws Exception {
        CompletableFuture<SaveResult> result = new CompletableFuture<>();
        storage.save(owner, SCOPE, slot(name), WardrobeStorage.Change.GEAR, result::complete);
        return result.get(10, TimeUnit.SECONDS);
    }

    private List<Integer> move(Move move) {
        List<Integer> moved = new ArrayList<>();
        storage.addMove(move);
        storage.runMoves(storage.moves(), (done, sets) -> moved.add(sets));
        return moved;
    }

    private static List<RecoveryFile.StoredSlot> gear(String armor) {
        return List.of(new RecoveryFile.StoredSlot(0, armor, 0, false, null));
    }

    private static List<WardrobeStorage.SlotWrite> slot(String name) {
        return List.of(new WardrobeStorage.SlotWrite(0, ArmorSet.empty(), 0, false, name));
    }

    private Path recoveryFile() {
        return dir.resolve(RecoveryFile.NAME);
    }

    private void breakTable() throws SQLException {
        sql("ALTER TABLE wardrobe_sets RENAME TO hidden");
    }

    private void repairTable() throws SQLException {
        sql("DROP TABLE IF EXISTS wardrobe_sets");
        sql("ALTER TABLE hidden RENAME TO wardrobe_sets");
    }

    private void row(String scope, int idx, String armor, int active) throws SQLException {
        sql("INSERT INTO wardrobe_sets (owner, scope, idx, armor, active) VALUES ('" + owner + "', '" + scope + "', "
                + idx + ", '" + armor + "', " + active + ")");
    }

    private List<String> rows(String scope) throws SQLException {
        try (Connection c = open(); Statement st = c.createStatement(); var rs = st.executeQuery(
                "SELECT idx, armor FROM wardrobe_sets WHERE scope = '" + scope + "' ORDER BY idx")) {
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getInt(1) + " " + rs.getString(2));
            }
            return rows;
        }
    }

    private void sql(String sql) throws SQLException {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("wardrobe.db"));
    }
}
