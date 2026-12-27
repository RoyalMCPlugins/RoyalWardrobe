package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalcommon.profile.ProfileKey;
import com.mystipixel.royalcommon.profile.ProfileRows;
import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalcommon.profile.Skyblock;
import com.mystipixel.royalcommon.profile.testing.PretendSkyblock;
import com.mystipixel.royalcommon.storage.MainThread;
import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Two storages on one database stand in for two servers. The SQLite cases share one file; the MySQL cases
 * run when RW_TEST_MYSQL_PORT is set (RW_TEST_MYSQL_USER and RW_TEST_MYSQL_PASSWORD default to root with
 * no password; the user needs CREATE DATABASE).
 */
class SharedWardrobeStorageTest {

    private static final String SCOPE = "default";

    @TempDir
    Path dir;

    private final List<WardrobeStorage> opened = new ArrayList<>();

    @AfterEach
    void close() {
        opened.forEach(storage -> storage.shutdown(true));
    }

    @Test
    void aStaleCopyIsNotSavedOverANewerOne() {
        WardrobeStorage a = sqlite("a");
        WardrobeStorage b = sqlite("b");
        UUID owner = UUID.randomUUID();

        assertNotNull(a.load(owner, SCOPE, 3));
        assertNotNull(b.load(owner, SCOPE, 3));
        assertEquals(WardrobeStorage.SaveResult.SAVED, a.saveAll(owner, SCOPE, named(0, "from a")));
        assertEquals(WardrobeStorage.SaveResult.CONFLICT, b.saveAll(owner, SCOPE, named(0, "from b")));
        assertEquals("from a", a.load(owner, SCOPE, 3).name(0));

        // reloading picks up the newer copy, after which this server may save again
        assertEquals("from a", b.load(owner, SCOPE, 3).name(0));
        assertEquals(WardrobeStorage.SaveResult.SAVED, b.saveAll(owner, SCOPE, named(0, "from b")));
        assertEquals("from b", a.load(owner, SCOPE, 3).name(0));
    }

    @Test
    void consecutiveSavesFromTheServerHoldingTheWardrobeAllLand() {
        WardrobeStorage a = sqlite("a");
        UUID owner = UUID.randomUUID();
        a.load(owner, SCOPE, 3);
        for (int i = 0; i < 5; i++) {
            assertEquals(WardrobeStorage.SaveResult.SAVED, a.saveAll(owner, SCOPE, named(1, "set " + i)));
        }
        assertEquals("set 4", a.load(owner, SCOPE, 3).name(1));
    }

    @Test
    void aWardrobeNeverLoadedHereIsNotSaved() {
        WardrobeStorage a = sqlite("a");
        UUID owner = UUID.randomUUID();
        assertEquals(WardrobeStorage.SaveResult.CONFLICT, a.saveAll(owner, SCOPE, named(0, "blind")));
    }

    @Test
    void aReleasedPlayerMustBeLoadedAgainBeforeSaving() {
        WardrobeStorage a = sqlite("a");
        UUID owner = UUID.randomUUID();
        a.load(owner, SCOPE, 3);
        a.release(owner);
        assertEquals(WardrobeStorage.SaveResult.CONFLICT, a.saveAll(owner, SCOPE, named(0, "after quit")));
    }

    @Test
    void sqliteNeverWaitsForAnotherServer() {
        WardrobeStorage a = sqlite("a");
        UUID owner = UUID.randomUUID();
        a.load(owner, SCOPE, 3);
        assertEquals(WardrobeStorage.Claim.READY, sqlite("b").awaitHandoff(owner));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RW_TEST_MYSQL_PORT", matches = "[0-9]+")
    void onMySqlTheNextServerWaitsUntilTheLastOneSaved() throws Exception {
        String database = freshDatabase();
        WardrobeStorage a = mysql("a", database);
        WardrobeStorage b = mysql("b", database);
        UUID owner = UUID.randomUUID();

        assertEquals(WardrobeStorage.Claim.READY, a.awaitHandoff(owner));
        a.load(owner, SCOPE, 3);
        assertEquals(WardrobeStorage.SaveResult.SAVED, a.saveAll(owner, SCOPE, named(2, "on a")));
        assertEquals(WardrobeStorage.Claim.BUSY, b.awaitHandoff(owner));

        a.release(owner);
        assertEquals(WardrobeStorage.Claim.READY, b.awaitHandoff(owner));
        assertEquals("on a", b.load(owner, SCOPE, 3).name(2));
        assertEquals(WardrobeStorage.SaveResult.SAVED, b.saveAll(owner, SCOPE, named(2, "on b")));
        // the server the player left can't write its old copy back
        assertEquals(WardrobeStorage.SaveResult.CONFLICT, a.saveAll(owner, SCOPE, named(2, "stale")));
        assertEquals(WardrobeStorage.Claim.BUSY, a.awaitHandoff(owner));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RW_TEST_MYSQL_PORT", matches = "[0-9]+")
    void onMySqlAStaleCopyIsNotSavedOverANewerOne() throws Exception {
        String database = freshDatabase();
        WardrobeStorage a = mysql("a", database);
        WardrobeStorage b = mysql("b", database);
        UUID owner = UUID.randomUUID();

        a.load(owner, SCOPE, 3);
        b.load(owner, SCOPE, 3);
        assertEquals(WardrobeStorage.SaveResult.SAVED, b.saveAll(owner, SCOPE, named(0, "from b")));
        assertEquals(WardrobeStorage.SaveResult.CONFLICT, a.saveAll(owner, SCOPE, named(0, "from a")));
        assertEquals("from b", b.load(owner, SCOPE, 3).name(0));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RW_TEST_MYSQL_PORT", matches = "[0-9]+")
    void onMySqlServersStartingTogetherMigrateOnce() throws Exception {
        String database = freshDatabase();
        List<Thread> threads = new ArrayList<>();
        List<WardrobeStorage> started = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 4; i++) {
            String id = "s" + i;
            threads.add(new Thread(() -> started.add(mysql(id, database))));
        }
        threads.forEach(Thread::start);
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(4, started.size());
        try (Connection c = DriverManager.getConnection(mysqlUrl(database), user(), password());
             Statement st = c.createStatement();
             var rs = st.executeQuery("SELECT version FROM wardrobe_schema_version")) {
            assertTrue(rs.next());
            assertEquals(WardrobeStorage.SCHEMA_VERSION, rs.getInt(1));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RW_TEST_MYSQL_PORT", matches = "[0-9]+")
    void onMySqlServersMovingAtOnceKeepEverySetOnce() throws Exception {
        String database = freshDatabase();
        WardrobeStorage a = mysql("a", database);
        WardrobeStorage b = mysql("b", database);
        ProfileKey one = ProfileKey.of(UUID.randomUUID(), UUID.randomUUID());
        ProfileKey two = ProfileKey.of(UUID.randomUUID(), UUID.randomUUID());
        try (Connection c = DriverManager.getConnection(mysqlUrl(database), user(), password())) {
            List<String> sets = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                sets.add("SET" + i);
                try (PreparedStatement st = c.prepareStatement(
                        "INSERT INTO wardrobe_sets (owner, scope, idx, armor, active) VALUES (?, ?, ?, ?, 0)")) {
                    st.setString(1, one.player().toString());
                    st.setString(2, one.scope());
                    st.setInt(3, i);
                    st.setString(4, "SET" + i);
                    st.executeUpdate();
                }
            }
            List<CompletableFuture<Void>> running = new ArrayList<>();
            for (WardrobeStorage server : List.of(a, b)) {
                running.add(CompletableFuture.runAsync(() -> {
                    for (int i = 0; i < 20; i++) {
                        move(server, one, two);
                        move(server, two, one);
                    }
                }));
            }
            for (CompletableFuture<Void> f : running) {
                f.get(60, TimeUnit.SECONDS);
            }
            move(b, two, one);
            List<String> stored = new ArrayList<>();
            try (Statement st = c.createStatement(); var rs = st.executeQuery(
                    "SELECT armor, scope FROM wardrobe_sets ORDER BY armor")) {
                while (rs.next()) {
                    stored.add(rs.getString(1));
                    assertEquals(one.scope(), rs.getString(2));
                }
            }
            assertEquals(sets, stored);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RW_TEST_MYSQL_PORT", matches = "[0-9]+")
    void onMySqlStaffMoveOldSetsAndHandThemBack() throws Exception {
        String database = freshDatabase();
        WardrobeStorage a = mysql("a", database);
        UUID owner = UUID.randomUUID();
        try (Connection c = DriverManager.getConnection(mysqlUrl(database), user(), password());
             Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO wardrobe_sets (owner, scope, idx, armor, active) VALUES ('" + owner + "', '"
                    + WardrobeStorage.PER_PLAYER + "', 4, 'SET', 0)");
            PretendSkyblock skyblock = new PretendSkyblock();
            UUID solo = skyblock.create(owner, "solo");
            ProfileScope with = scope(a, skyblock);
            assertEquals(ProfileScope.Outcome.MOVED, with.moveOldData(owner).get(20, TimeUnit.SECONDS));
            assertEquals(solo + " 4", place(st));
            skyblock.join(owner, solo);
            for (int i = 0; i < 500 && !with.now(owner).ready(); i++) {
                Thread.sleep(10);
            }
            assertTrue(with.now(owner).ready());
            with.stop();
            a.shutdown(true);

            WardrobeStorage again = mysql("a", database);
            ProfileScope without = scope(again, new PretendSkyblock(Skyblock.State.ABSENT));
            assertFalse(without.now(owner).ready());
            assertTrue(without.confirmRemoval("Admin"));
            without.stop();
            without = scope(again, new PretendSkyblock(Skyblock.State.ABSENT));
            assertEquals(ProfileScope.Outcome.MOVED, without.handBack(owner, solo).get(20, TimeUnit.SECONDS));
            assertEquals(WardrobeStorage.PER_PLAYER + " 4", place(st));

            // nothing moves while another server still has it open
            WardrobeStorage b = mysql("b", database);
            b.load(owner, "elsewhere", 3);
            st.executeUpdate("UPDATE wardrobe_sets SET scope = '" + solo + "'");
            assertEquals(ProfileScope.Outcome.ON_ANOTHER_SERVER, without.handBack(owner, solo).get(20, TimeUnit.SECONDS));
            ProfileKey from = ProfileKey.of(owner, solo);
            ProfileKey to = ProfileKey.of(owner, UUID.randomUUID());
            assertThrows(ProfileRows.NotYetException.class, () -> again.move(from, to));
            assertEquals(solo + " 4", place(st));
            b.release(owner);
            again.move(from, to);
            assertEquals(to.scope() + " 0", place(st));
        }
    }

    private static void move(WardrobeStorage server, ProfileKey from, ProfileKey to) {
        try {
            server.move(from, to);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private ProfileScope scope(WardrobeStorage storage, PretendSkyblock skyblock) throws Exception {
        ProfileScope scope = storage.profileRows(ProfileScope.builder(dir.resolve("a").toFile(), Logger.getLogger("t")))
                .skyblock(skyblock).mainThread(MainThread.direct()).build();
        scope.start();
        return scope;
    }

    private static String place(Statement st) throws Exception {
        try (var rs = st.executeQuery("SELECT scope, idx FROM wardrobe_sets")) {
            assertTrue(rs.next());
            String place = rs.getString(1) + " " + rs.getInt(2);
            assertFalse(rs.next());
            return place;
        }
    }

    private static List<WardrobeStorage.SlotWrite> named(int idx, String name) {
        return List.of(new WardrobeStorage.SlotWrite(idx, ArmorSet.empty(), 0, false, name));
    }

    private WardrobeStorage sqlite(String serverId) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "SQLITE");
        // relative to each server's own data folder, so both open the same file
        config.set("storage.sqlite-file", "../wardrobe.db");
        config.set("storage.server-id", serverId);
        return open(serverId, config);
    }

    private WardrobeStorage mysql(String serverId, String database) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "MYSQL");
        config.set("storage.server-id", serverId);
        config.set("storage.mysql.host", "127.0.0.1");
        config.set("storage.mysql.port", Integer.parseInt(System.getenv("RW_TEST_MYSQL_PORT")));
        config.set("storage.mysql.database", database);
        config.set("storage.mysql.username", user());
        config.set("storage.mysql.password", password());
        config.set("storage.mysql.pool-size", 4);
        return open(serverId, config);
    }

    private WardrobeStorage open(String serverId, YamlConfiguration config) {
        try {
            Path folder = Files.createDirectories(dir.resolve(serverId));
            JavaPlugin plugin = mock(JavaPlugin.class);
            when(plugin.getConfig()).thenReturn(config);
            when(plugin.getDataFolder()).thenReturn(folder.toFile());
            when(plugin.getLogger()).thenReturn(Logger.getLogger("wardrobe-test-" + serverId));
            WardrobeStorage storage = new WardrobeStorage(plugin);
            assertTrue(storage.connect(), "storage " + serverId + " connects");
            opened.add(storage);
            return storage;
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String freshDatabase() throws Exception {
        String name = "sdb_rwtest_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(mysqlUrl(""), user(), password());
             Statement st = c.createStatement()) {
            st.executeUpdate("CREATE DATABASE " + name);
        }
        return name;
    }

    private static String mysqlUrl(String database) {
        return "jdbc:mysql://127.0.0.1:" + System.getenv("RW_TEST_MYSQL_PORT") + "/" + database
                + "?useSSL=false&allowPublicKeyRetrieval=true";
    }

    private static String user() {
        return System.getenv().getOrDefault("RW_TEST_MYSQL_USER", "root");
    }

    private static String password() {
        return System.getenv().getOrDefault("RW_TEST_MYSQL_PASSWORD", "");
    }
}
