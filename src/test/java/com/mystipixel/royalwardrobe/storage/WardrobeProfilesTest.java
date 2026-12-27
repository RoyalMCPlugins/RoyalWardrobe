package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalcommon.profile.ProfileAnswer;
import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileListener;
import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalcommon.profile.ProfileScope.Outcome;
import com.mystipixel.royalcommon.profile.Skyblock.State;
import com.mystipixel.royalcommon.profile.testing.PretendSkyblock;
import com.mystipixel.royalcommon.storage.MainThread;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Wardrobes that change hands: RoyalSkyblock added, co-ops left, profiles deleted, RoyalSkyblock removed. */
class WardrobeProfilesTest {

    private static final String GLOBAL = WardrobeStorage.PER_PLAYER;

    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final List<UUID> waiting = new CopyOnWriteArrayList<>();

    @TempDir
    Path plugins;

    private Path dir;
    private WardrobeStorage storage;
    private ProfileScope profiles;
    private PretendSkyblock skyblock;

    @AfterEach
    void stop() {
        if (storage != null) {
            profiles.stop();
            storage.shutdown(true);
            storage = null;
        }
    }

    @Test
    void anOldWardrobeGoesToTheOldestProfileThatIsNotIronmanOnce() throws Exception {
        start(State.ABSENT);
        row(owner, GLOBAL, 0, "WORN", 1);
        row(owner, GLOBAL, 2, "ONE", 0);
        row(owner, GLOBAL, 5, "TWO", 0);
        stop();
        start(State.RUNNING);
        UUID ironman = skyblock.create(owner, "ironman");
        UUID solo = skyblock.create(owner, "solo");
        UUID later = skyblock.create(owner, "solo");
        skyblock.join(owner, ironman);
        waitFor(() -> profiles.now(owner).ready());

        assertEquals(List.of(), rows(owner, GLOBAL));
        assertEquals(List.of(), rows(owner, ironman.toString()));
        assertEquals(List.of(), rows(owner, later.toString()));
        assertEquals(List.of("2 ONE", "5 TWO"), rows(owner, solo.toString()));
        assertTrue(Files.exists(dir.resolve("wardrobe.db.before-profiles")));

        // what turns up later is for staff
        skyblock.quit(owner);
        row(owner, GLOBAL, 2, "NEW", 0);
        skyblock.join(owner, solo);
        waitFor(() -> profiles.now(owner).ready());
        assertEquals(List.of("2 NEW"), rows(owner, GLOBAL));
        assertEquals(List.of(owner), profiles.oldData(5).get(10, TimeUnit.SECONDS));
        assertEquals(Outcome.MOVED, profiles.moveOldData(owner).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("0 NEW", "2 ONE", "5 TWO"), rows(owner, solo.toString()));
        assertEquals(Outcome.NOTHING_THERE, profiles.moveOldData(owner).get(10, TimeUnit.SECONDS));
    }

    @Test
    void anOldWardrobeWaitsForAProfileThatIsNotIronman() throws Exception {
        start(State.ABSENT);
        row(owner, GLOBAL, 0, "ONE", 0);
        stop();
        start(State.RUNNING);
        UUID ironman = skyblock.create(owner, "ironman");
        skyblock.join(owner, ironman);
        waitFor(() -> profiles.now(owner).ready());
        assertEquals(List.of("0 ONE"), rows(owner, GLOBAL));
        assertEquals(List.of(owner), waiting);

        UUID solo = skyblock.create(owner, "solo");
        skyblock.switchTo(owner, solo);
        waitFor(() -> profiles.now(owner).ready());
        assertEquals(List.of("0 ONE"), rows(owner, solo.toString()));
    }

    @Test
    void aFormerMembersSetsFollowThem() throws Exception {
        start(State.RUNNING);
        UUID coop = skyblock.create(other, "coop");
        UUID solo = skyblock.create(owner, "solo");
        skyblock.addMember(coop, owner);
        skyblock.join(owner, coop);
        waitFor(() -> profiles.now(owner).ready());
        row(owner, coop.toString(), 0, "WORN", 1);
        row(owner, coop.toString(), 1, "ONE", 0);
        row(owner, coop.toString(), 4, "TWO", 0);
        row(owner, solo.toString(), 0, "OWN", 0);
        row(other, coop.toString(), 0, "THEIRS", 0);
        load(owner, solo.toString());

        skyblock.kick(coop, owner, solo);
        ProfileKey from = ProfileKey.of(owner, coop);
        waitFor(() -> profiles.isCurrent(ProfileKey.of(owner, solo)) && rowsOf(from).isEmpty());
        assertEquals(List.of("0 OWN", "1 ONE", "2 TWO"), rows(owner, solo.toString()));
        assertEquals(List.of("0 THEIRS"), rows(other, coop.toString()));
        assertEquals(2, storage.takenFrom(from));
        // a copy read before the move is not saved over it
        assertEquals(SaveResult.CONFLICT, save(owner, solo.toString(), "stale"));
    }

    @Test
    void forfeitedAndDeletedWardrobes() throws Exception {
        start(State.RUNNING);
        UUID coop = skyblock.create(other, "coop");
        skyblock.addMember(coop, owner);
        row(owner, coop.toString(), 0, "ONE", 0);
        row(other, coop.toString(), 0, "OWN", 0);
        skyblock.removeMember(coop, owner, true);
        skyblock.claim(coop, owner, other);
        waitFor(() -> rowsOf(ProfileKey.of(owner, coop)).isEmpty());
        assertEquals(List.of("0 OWN", "1 ONE"), rows(other, coop.toString()));

        skyblock.delete(coop);
        waitFor(() -> rowsOf(ProfileKey.of(other, coop)).isEmpty());
    }

    @Test
    void aMoveWaitsForAChangeThatIsNotSavedYet() throws Exception {
        start(State.ABSENT);
        row(owner, GLOBAL, 0, "ONE", 0);
        stop();
        start(State.RUNNING);
        UUID solo = skyblock.create(owner, "solo");
        load(owner, solo.toString());
        sql("ALTER TABLE wardrobe_sets RENAME TO hidden");
        assertEquals(SaveResult.FAILED, save(owner, solo.toString(), "late"));
        sql("ALTER TABLE hidden RENAME TO wardrobe_sets");

        assertEquals(Outcome.BUSY, profiles.moveOldData(owner).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("0 ONE"), rows(owner, GLOBAL));
        assertEquals(SaveResult.SAVED, save(owner, solo.toString(), "late"));
        storage.submit(() -> storage.settled(owner, solo.toString()));
        assertEquals(Outcome.MOVED, profiles.moveOldData(owner).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("0 ", "1 ONE"), rows(owner, solo.toString()));
    }

    @Test
    void withoutRoyalSkyblockWardrobesStayClosedUntilStaffConfirm() throws Exception {
        start(State.RUNNING);
        UUID solo = skyblock.create(owner, "solo");
        skyblock.join(owner, solo);
        waitFor(() -> profiles.now(owner).ready());
        row(owner, solo.toString(), 3, "ONE", 0);
        stop();

        start(State.ABSENT);
        assertEquals(ProfileAnswer.Reason.SKYBLOCK_MISSING, profiles.now(owner).reason());
        assertTrue(profiles.confirmRemoval("Admin"));
        assertFalse(profiles.now(owner).ready());
        stop();

        start(State.ABSENT);
        assertEquals(GLOBAL, profiles.now(owner).key().scope());
        assertEquals(Outcome.MOVED, profiles.handBack(owner, solo).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("3 ONE"), rows(owner, GLOBAL));
    }

    private void start(State state) throws Exception {
        dir = Files.createDirectories(plugins.resolve("RoyalWardrobe"));
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "SQLITE");
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("wardrobe-profiles-test"));
        storage = new WardrobeStorage(plugin);
        assertTrue(storage.connect());
        skyblock = new PretendSkyblock(state);
        profiles = storage.profileRows(ProfileScope.builder(dir.toFile(), plugin.getLogger()))
                .skyblock(skyblock).mainThread(MainThread.direct()).listener(new ProfileListener() {
                    @Override
                    public void oldDataWaits(UUID player) {
                        waiting.add(player);
                    }
                }).build();
        profiles.start();
    }

    private void waitFor(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "took too long");
            Thread.sleep(10);
        }
    }

    // on the writer thread, as the plugin does
    private void load(UUID player, String scope) throws Exception {
        CompletableFuture<Object> loaded = new CompletableFuture<>();
        storage.submit(() -> loaded.complete(storage.load(player, scope, 3)));
        loaded.get(10, TimeUnit.SECONDS);
    }

    private SaveResult save(UUID player, String scope, String name) throws Exception {
        CompletableFuture<SaveResult> result = new CompletableFuture<>();
        storage.save(player, scope, List.of(new WardrobeStorage.SlotWrite(0, ArmorSet.empty(), 0, false, name)),
                WardrobeStorage.Change.GEAR, result::complete);
        return result.get(10, TimeUnit.SECONDS);
    }

    private void row(UUID player, String scope, int idx, String armor, int active) throws SQLException {
        sql("INSERT INTO wardrobe_sets (owner, scope, idx, armor, active) VALUES ('" + player + "', '" + scope + "', "
                + idx + ", '" + armor + "', " + active + ")");
    }

    private List<String> rowsOf(ProfileKey key) {
        try {
            return rows(key.player(), key.scope());
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> rows(UUID player, String scope) throws SQLException {
        try (Connection c = open(); Statement st = c.createStatement(); var rs = st.executeQuery("SELECT idx, armor FROM"
                + " wardrobe_sets WHERE owner = '" + player + "' AND scope = '" + scope + "' ORDER BY idx")) {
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
