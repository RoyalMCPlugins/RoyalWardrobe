package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import com.mystipixel.royalwardrobe.wardrobe.ItemCodec;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import com.mystipixel.royalcommon.config.BadYamlException;
import com.mystipixel.royalcommon.config.DataFile;
import com.mystipixel.royalcommon.storage.Database;
import com.mystipixel.royalcommon.storage.DatabaseSettings;
import com.mystipixel.royalcommon.storage.Dialect;
import com.mystipixel.royalcommon.storage.DuplicateServerCheck;
import com.mystipixel.royalcommon.storage.PlayerHandoff;
import com.mystipixel.royalcommon.storage.SchemaVersion;
import com.mystipixel.royalcommon.storage.ServerId;
import com.mystipixel.royalcommon.storage.SqlFailures;
import com.mystipixel.royalcommon.storage.TxRunner;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Wardrobe persistence over HikariCP (SQLite or MySQL). One row per set:
 * {@code (owner, scope, idx) -> armor, first_worn, active}. The active set's items are on the player,
 * so its row stores empty armor with {@code active=1}.
 *
 * <p>Servers sharing a MySQL database: each wardrobe has a version in {@code wardrobe_versions} that
 * every save raises, and a save only commits when the version is the one this server last loaded or
 * wrote. A player's wardrobe is loaded only after the server they came from has written everything
 * ({@link PlayerHandoff}).
 *
 * <p>Changes the table can't take (an outage) are kept in {@link RecoveryFile} until it can, across a
 * restart if need be.
 */
public final class WardrobeStorage {

    /** How a save ended. CONFLICT: another server changed this wardrobe since it was loaded here; nothing was written. */
    public enum SaveResult { SAVED, CONFLICT, FAILED }

    /** Whether a player's wardrobe may be loaded here. BUSY: the server they came from is still saving it. */
    public enum Claim { READY, BUSY, FAILED }

    static final int SCHEMA_VERSION = 1;

    // bound on a stored index, so one bad row can't make a load allocate millions of slots
    private static final int MAX_SLOTS = 9 * 64;
    private static final Duration HANDOFF_WAIT = Duration.ofSeconds(5);
    private static final Duration HANDOFF_STALE = Duration.ofSeconds(60);

    // while running: a locked SQLite file is waited for 5 s per attempt, and a write that still fails is
    // reported to the player and retried later
    private static final int WRITE_ATTEMPTS = 2;

    // a write waiting longer than this for the database locks the wardrobe until it is through
    private static final long SLOW_MILLIS = 3000;

    private final JavaPlugin plugin;
    private Database database;
    private TxRunner db;
    private PlayerHandoff handoff;
    private DuplicateServerCheck duplicates;      // null on SQLite
    private RecoveryFile recovery;
    private final UnsavedWrites writes = new UnsavedWrites();
    // held while a snapshot of the unsaved writes goes to disk, so an older one never lands last
    private final Object recoveryOrder = new Object();
    // set by shutdown() and kept: a write or a player save that ends after it must not shorten the file again
    private volatile boolean keepEverything;
    private volatile boolean playersAlwaysSaved;
    // set by shutdown(): once the database has failed, the rest of the queue is not tried against it
    private volatile boolean draining;
    private volatile boolean gaveUp;
    // changed on the writer thread only: the version this server last loaded or wrote for each wardrobe
    private final Map<UnsavedWrites.Key, Long> known = new ConcurrentHashMap<>();
    // writer thread only: wardrobes with a failed write not yet landed, so the table is behind the player.
    // Cleared by settled(), never by a later save of other slots.
    private final java.util.Set<UnsavedWrites.Key> unsaved = new java.util.HashSet<>();
    // writer thread only: the last write that failed while it may have been committing, per wardrobe
    private final Map<UnsavedWrites.Key, List<RecoveryFile.StoredSlot>> maybeWritten = new java.util.HashMap<>();
    // writer thread only: slots of the writes refused since the wardrobe was loaded
    private final Map<UnsavedWrites.Key, java.util.Set<Integer>> refusedSlots = new java.util.HashMap<>();
    // writer thread only: players who left but whose markSaved failed; retried by tick()
    private final java.util.Set<UUID> releasing = new java.util.HashSet<>();

    // one thread, so saves for the same slot commit in order; shutdown() drains it before closing the pool
    private ExecutorService writer;

    public WardrobeStorage(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean connect() {
        try {
            ConfigurationSection storage = plugin.getConfig().getConfigurationSection("storage");
            String serverId = ServerId.resolve(storage == null ? "" : storage.getString("server-id", ""),
                    plugin.getDataFolder().toPath());
            this.recovery = new RecoveryFile(DataFile.of(plugin.getDataFolder(), RecoveryFile.NAME));
            recovery.load();
            this.database = Database.open(DatabaseSettings.from(withTimeouts(storage))
                    .poolName("RoyalWardrobe")
                    .sqliteFile("wardrobe.db")
                    .mysqlDatabase("royalwardrobe")
                    .build(), plugin.getDataFolder(), plugin.getLogger());
            this.db = database.tx();             // patient: a failure here stops the plugin
            this.writer = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "RoyalWardrobe-writer");
                t.setDaemon(false);              // must finish its queue before the JVM exits
                return t;
            });
            migrate();
            PlayerHandoff startup = new PlayerHandoff(db, "wardrobe", serverId, HANDOFF_STALE);
            startup.createTable();
            startup.releaseLeftovers();
            if (database.dialect() == Dialect.MYSQL) {
                this.duplicates = new DuplicateServerCheck(db, "wardrobe", serverId, plugin.getLogger());
                duplicates.createTable();
            }
            replayUnsaved();
            runMoves(recovery.moves(), (move, sets) -> { });
            this.db = new TxRunner(database.dataSource(), WRITE_ATTEMPTS);
            this.handoff = new PlayerHandoff(db, "wardrobe", serverId, HANDOFF_STALE);
            return true;
        } catch (BadYamlException | SQLException | IOException e) {
            plugin.getLogger().severe("RoyalWardrobe storage could not start: " + e.getMessage());
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "RoyalWardrobe storage could not start: " + e.getMessage(), e);
        }
        if (writer != null) {
            writer.shutdown();
        }
        if (database != null) {
            database.close();
        }
        return false;
    }

    /**
     * A copy of the storage section whose MySQL properties have network timeouts, unless the admin set their
     * own. Without them a connection that hangs instead of failing blocks every player's wardrobe for good.
     */
    static ConfigurationSection withTimeouts(ConfigurationSection storage) {
        MemoryConfiguration copy = new MemoryConfiguration();
        if (storage != null) {
            storage.getValues(true).forEach((key, value) -> {
                if (!(value instanceof ConfigurationSection)) {
                    copy.set(key, value);
                }
            });
        }
        String properties = copy.getString("mysql.properties", DatabaseSettings.DEFAULT_MYSQL_PROPERTIES);
        for (String timeout : new String[]{"connectTimeout=5000", "socketTimeout=30000"}) {
            if (!properties.contains(timeout.substring(0, timeout.indexOf('=') + 1))) {
                properties += (properties.isBlank() ? "" : "&") + timeout;
            }
        }
        copy.set("mysql.properties", properties);
        return copy;
    }

    // servers sharing a MySQL database that start together take turns here; the second finds nothing to do
    private void migrate() throws SQLException {
        int before = new SchemaVersion(db, "wardrobe").ensure(SCHEMA_VERSION, (c, dialect, from, to) -> {
            if (from < 1) {
                createTables(c);
            }
        });
        if (before < SCHEMA_VERSION) {
            plugin.getLogger().info("Database schema migrated from version " + before + " to " + SCHEMA_VERSION + ".");
        }
    }

    private void createTables(Connection c) throws SQLException {
        String armorType = database.dialect() == Dialect.MYSQL ? "MEDIUMTEXT" : "TEXT";
        String ddl = "CREATE TABLE IF NOT EXISTS wardrobe_sets ("
                + "owner VARCHAR(36) NOT NULL, "
                + "scope VARCHAR(64) NOT NULL, "
                + "idx INT NOT NULL, "
                + "armor " + armorType + " NOT NULL, "
                + "first_worn BIGINT NOT NULL DEFAULT 0, "
                + "active INT NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (owner, scope, idx))";
        try (Statement st = c.createStatement()) {
            st.executeUpdate(ddl);
            // v1 tables had only the armor column
            addColumnIfMissing(c, "wardrobe_sets", "first_worn", "BIGINT NOT NULL DEFAULT 0");
            addColumnIfMissing(c, "wardrobe_sets", "active", "INT NOT NULL DEFAULT 0");
            addColumnIfMissing(c, "wardrobe_sets", "set_name", "VARCHAR(48)");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS wardrobe_versions ("
                    + "owner VARCHAR(36) NOT NULL, "
                    + "scope VARCHAR(64) NOT NULL, "
                    + "version BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (owner, scope))");
        }
    }

    // a failure stops startup: a wardrobe saved without its columns would lose set names or the active set
    private void addColumnIfMissing(Connection c, String table, String column, String definition) throws SQLException {
        DatabaseMetaData meta = c.getMetaData();
        try (ResultSet rs = meta.getColumns(c.getCatalog(), null, table, column)) {
            if (rs.next()) {
                return;
            }
        }
        try (Statement st = c.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            plugin.getLogger().info("Added missing column " + table + "." + column + ".");
        }
    }

    /**
     * Waits until the server the player came from has saved their wardrobe. Blocks for up to a few
     * seconds, so call it off the main thread and off the writer thread; {@link #load} then records
     * that this server has the player.
     */
    public Claim awaitHandoff(UUID owner) {
        try {
            PlayerHandoff.Result result = handoff.awaitSaved(owner, HANDOFF_WAIT);
            if (!result.ready()) {
                plugin.getLogger().warning("Wardrobe of " + owner + " is still open on server " + result.holder()
                        + "; not loading it here yet.");
                return Claim.BUSY;
            }
            return Claim.READY;
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not check where the wardrobe of " + owner + " was last used", e);
            return Claim.FAILED;
        }
    }

    /**
     * Records that every write for this player has committed, so another server may load their wardrobe.
     * Call on the writer thread, after their last queued write.
     */
    public void release(UUID owner) {
        if (unsaved.stream().anyMatch(key -> key.owner().equals(owner))) {
            return;                              // released once the failed write lands or is dropped
        }
        known.keySet().removeIf(key -> key.owner().equals(owner));
        maybeWritten.keySet().removeIf(key -> key.owner().equals(owner));
        refusedSlots.keySet().removeIf(key -> key.owner().equals(owner));
        releasing.add(owner);
        markSaved(owner);
    }

    private void markSaved(UUID owner) {
        if (gaveUp) {
            return;                              // the claim goes stale by itself
        }
        try {
            handoff.markSaved(owner);
            releasing.remove(owner);
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Could not mark the wardrobe of " + owner + " as saved;"
                    + " retrying every " + heartbeatInterval().toSeconds() + "s", e);
        }
    }

    /** A wardrobe's failed write has landed or been dropped; its owner may be released again. Writer thread. */
    public void settled(UUID owner, String scope) {
        unsaved.remove(new UnsavedWrites.Key(owner, scope));
    }

    /**
     * Retries releases that failed, then keeps this server's claims on its players alive. Call on the
     * writer thread every {@link #heartbeatInterval()}.
     */
    public void tick() {
        if (draining) {
            return;
        }
        for (UUID owner : java.util.List.copyOf(releasing)) {
            markSaved(owner);
        }
        try {
            handoff.heartbeat();
            if (duplicates != null) {
                duplicates.beat();
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Could not refresh wardrobe claims", e);
        }
    }

    public static Duration heartbeatInterval() {
        return HANDOFF_STALE.dividedBy(4);
    }

    /**
     * Load a player's wardrobe, or {@code null} if it could not be read. Never return an empty wardrobe
     * on failure: storing into a "free" slot would overwrite the real set. A row that fails to decode is
     * flagged corrupt instead. The result can exceed {@code capacity} if the menu shrank; those slots
     * show locked so their gear can still be taken out.
     */
    public WardrobeData load(UUID owner, String scope, int capacity) {
        List<RecoveryFile.StoredSlot> rows;
        try {
            // before the read: a quit on this server queued ahead of this load has released the player by now
            handoff.markActive(owner);
            releasing.remove(owner);             // back before the release of their last visit got through
            try (Connection c = database.dataSource().getConnection()) {
                // version first: a write landing between the two reads leaves it behind, so the next save
                // is refused rather than written over rows this server never saw
                long version = readVersion(c, owner, scope, "");
                rows = readRows(c, owner, scope);
                known.put(new UnsavedWrites.Key(owner, scope), version);
                maybeWritten.remove(new UnsavedWrites.Key(owner, scope));
                refusedSlots.remove(new UnsavedWrites.Key(owner, scope));
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to load wardrobe for " + owner + "/" + scope, e);
            return null;
        }
        return decode(owner, scope, rows, capacity);
    }

    /** Read a wardrobe for an admin to look at, without claiming its owner. Null when it can't be read. Writer thread. */
    public WardrobeData peek(UUID owner, String scope, int capacity) {
        try (Connection c = database.dataSource().getConnection()) {
            return decode(owner, scope, readRows(c, owner, scope), capacity);
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Could not read the wardrobe of " + owner + "/" + scope, e);
            return null;
        }
    }

    /** The scopes this player has a wardrobe in, or null when that can't be read. Writer thread. */
    public List<String> scopes(UUID owner) {
        try (Connection c = database.dataSource().getConnection(); PreparedStatement st = c.prepareStatement(
                "SELECT DISTINCT scope FROM wardrobe_sets WHERE owner = ? ORDER BY scope")) {
            st.setString(1, owner.toString());
            try (ResultSet rs = st.executeQuery()) {
                List<String> scopes = new ArrayList<>();
                while (rs.next()) {
                    scopes.add(rs.getString(1));
                }
                return scopes;
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Could not read the wardrobes of " + owner, e);
            return null;
        }
    }

    public enum ClearOutcome { CLEARED, NOT_DAMAGED, BUSY, FAILED }

    /** @param file where the damaged data was kept, inside the plugin folder; null unless cleared */
    public record Cleared(ClearOutcome outcome, String file) {
    }

    /**
     * Empty a slot whose stored set can't be decoded, after copying what is there to a file. BUSY when a change
     * to the wardrobe isn't saved yet or another server has it open. The caller has dropped any live copy.
     * Writer thread.
     */
    public Cleared clearDamaged(UUID owner, String scope, int idx) {
        try {
            if (unsaved.contains(new UnsavedWrites.Key(owner, scope))
                    || !handoff.awaitSaved(owner, Duration.ZERO).ready()) {
                return new Cleared(ClearOutcome.BUSY, null);
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not check where the wardrobe of " + owner + " is in use", e);
            return new Cleared(ClearOutcome.FAILED, null);
        }
        String name = "damaged/" + owner + "_" + scope.replaceAll("[^A-Za-z0-9-]", "_") + "_slot" + (idx + 1) + "_"
                + System.currentTimeMillis() + ".txt";
        try {
            boolean cleared = db.inTransaction(tx -> {
                Connection c = tx.connection();
                long version = lockVersion(tx, owner, scope);
                RecoveryFile.StoredSlot row = readRows(c, owner, scope).stream()
                        .filter(slot -> slot.idx() == idx && isDamaged(slot)).findFirst().orElse(null);
                if (row == null) {
                    return false;
                }
                try {
                    java.nio.file.Path file = plugin.getDataFolder().toPath().resolve(name);
                    java.nio.file.Files.createDirectories(file.getParent());
                    java.nio.file.Files.writeString(file, String.valueOf(row.armor()));
                } catch (IOException e) {
                    throw new SQLException("the damaged data could not be copied to " + name, e);
                }
                deleteRow(c, owner, scope, idx);
                setVersion(c, owner, scope, version + 1);
                return true;
            });
            known.remove(new UnsavedWrites.Key(owner, scope));
            if (!cleared) {
                return new Cleared(ClearOutcome.NOT_DAMAGED, null);
            }
            plugin.getLogger().info("Cleared damaged wardrobe slot " + (idx + 1) + " of " + owner + "/" + scope
                    + "; its data is in " + name + ".");
            return new Cleared(ClearOutcome.CLEARED, name);
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not clear wardrobe slot " + (idx + 1) + " of " + owner + "/"
                    + scope, e);
            return new Cleared(ClearOutcome.FAILED, null);
        }
    }

    private static boolean isDamaged(RecoveryFile.StoredSlot slot) {
        if (slot.active()) {
            return false;
        }
        try {
            ItemCodec.decode(slot.armor());
            return false;
        } catch (RuntimeException damaged) {
            return true;
        }
    }

    /** How many wardrobes have changes the database would not take, still being retried. */
    public int failingWardrobes() {
        return writes.failedCount();
    }

    private static List<RecoveryFile.StoredSlot> readRows(Connection c, UUID owner, String scope) throws SQLException {
        List<RecoveryFile.StoredSlot> rows = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT idx, armor, first_worn, active, set_name"
                + " FROM wardrobe_sets WHERE owner = ? AND scope = ? ORDER BY idx")) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    int idx = rs.getInt("idx");
                    if (idx >= 0 && idx < MAX_SLOTS) {
                        rows.add(new RecoveryFile.StoredSlot(idx, rs.getString("armor"), rs.getLong("first_worn"),
                                rs.getInt("active") == 1, rs.getString("set_name")));
                    }
                }
            }
        }
        return rows;
    }

    private WardrobeData decode(UUID owner, String scope, List<RecoveryFile.StoredSlot> rows, int capacity) {
        int size = capacity;
        for (RecoveryFile.StoredSlot row : rows) {
            size = Math.max(size, row.idx() + 1);
        }
        ArmorSet[] sets = new ArmorSet[size];
        long[] firstWorn = new long[size];
        String[] names = new String[size];
        boolean[] corrupt = new boolean[size];
        for (int i = 0; i < size; i++) {
            sets[i] = ArmorSet.empty();
        }
        int activeIndex = -1;
        for (RecoveryFile.StoredSlot row : rows) {
            int idx = row.idx();
            firstWorn[idx] = row.firstWorn();
            names[idx] = row.name();
            if (row.active()) {
                activeIndex = idx;                    // items are on the player, not in storage
                continue;
            }
            try {
                sets[idx] = new ArmorSet(ItemCodec.decode(row.armor()));
            } catch (RuntimeException badRow) {
                corrupt[idx] = true;
                plugin.getLogger().log(Level.SEVERE, "Wardrobe slot " + (idx + 1) + " for " + owner + "/" + scope
                        + " could not be decoded; it is locked and left untouched in the database.", badRow);
            }
        }
        return new WardrobeData(sets, firstWorn, names, corrupt, activeIndex);
    }

    /** Queue a write on the single writer thread. Ordering per slot is guaranteed; drained on shutdown. */
    public void submit(Runnable write) {
        if (writer == null || writer.isShutdown()) {
            write.run();                         // fall back to the caller rather than drop the write
            return;
        }
        try {
            writer.execute(write);
        } catch (java.util.concurrent.RejectedExecutionException shutDown) {
            write.run();                         // shut down between the check and here
        }
    }

    /** One slot's full state, as {@link #saveAll} writes it. */
    public record SlotWrite(int idx, ArmorSet set, long firstWorn, boolean active, String name) {

        // snapshots item stacks, so call it on the main thread
        public static SlotWrite of(WardrobeData data, int index) {
            return new SlotWrite(index, data.set(index).snapshot(), data.firstWorn(index),
                    data.activeIndex() == index, data.name(index));
        }
    }

    /** What a save is for. NAME: no gear moved. RETRY: the same state as an earlier save that failed. */
    public enum Change { GEAR, NAME, RETRY }

    /**
     * Queue a save of several slots, all or nothing. Until it is in the table the change is remembered, so
     * a stop during an outage doesn't lose it. {@code done} runs on the writer thread. Main thread.
     */
    public void save(UUID owner, String scope, List<SlotWrite> slots, Change change, Consumer<SaveResult> done) {
        UnsavedWrites.Key key = new UnsavedWrites.Key(owner, scope);
        writes.queued(key, slots, change == Change.RETRY, System.nanoTime());
        submit(() -> {
            SaveResult result = saveAll(owner, scope, slots);
            boolean rewrite;
            if (result == SaveResult.FAILED) {
                writes.failed(key);
                rewrite = true;
            } else {
                if (result == SaveResult.CONFLICT && change != Change.NAME) {
                    hold(key, stored(slots));
                }
                rewrite = writes.settled(key, slots);
            }
            if (rewrite) {
                writeRecovery();
            }
            done.accept(result);
        });
    }

    /** Whether a save of this wardrobe has been waiting for the database for several seconds. */
    public boolean isSavingSlowly(UUID owner, String scope) {
        return writes.waitingLongerThan(new UnsavedWrites.Key(owner, scope), SLOW_MILLIS, System.nanoTime());
    }

    /**
     * Call right before the player's own save; run the result once that save is known to be written. Only
     * then may their unsaved wardrobe changes be stored at the next start: with an older inventory on the
     * other side they would copy or lose gear.
     */
    public Runnable playerSave(UUID owner, String scope) {
        UnsavedWrites.Key key = new UnsavedWrites.Key(owner, scope);
        long mark = writes.mark(key);
        return () -> {
            if (writes.playerSaved(key, mark)) {
                // not on the writer thread: that may be stuck on the very outage this is about
                if (plugin.isEnabled()) {
                    plugin.getServer().getScheduler().runTaskAsynchronously(plugin, this::writeRecovery);
                } else {
                    writeRecovery();
                }
            }
        };
    }

    /** Whether this wardrobe has changes on the way whose player side isn't known to be saved. */
    public boolean needsPlayerSave(UUID owner, String scope) {
        return writes.needsPlayerSave(new UnsavedWrites.Key(owner, scope));
    }

    /** Gear that could not be put back by itself, for {@code /wardrobe failed}. */
    public RecoveryFile recovery() {
        return recovery;
    }

    private void writeRecovery() {
        // shutdown() interrupts a writer that takes too long, and a file can't be written by an interrupted thread
        boolean interrupted = Thread.interrupted();
        try {
            writeRecoveryNow();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void writeRecoveryNow() {
        synchronized (recoveryOrder) {
            List<RecoveryFile.Unsaved> unsavedNow = new ArrayList<>();
            for (UnsavedWrites.Pending p : writes.pending(known, keepEverything, playersAlwaysSaved)) {
                unsavedNow.add(new RecoveryFile.Unsaved(p.key().owner(), p.key().scope(), p.version(), p.playerSaved(),
                        stored(p.writes())));
            }
            try {
                recovery.replaceUnsaved(unsavedNow);
            } catch (IOException e) {
                plugin.getLogger().log(Level.SEVERE, "Could not write " + RecoveryFile.NAME + ". These wardrobe changes"
                        + " are in memory only: " + unsavedNow, e);
            }
        }
    }

    private void hold(UnsavedWrites.Key key, List<RecoveryFile.StoredSlot> slots) {
        java.util.Set<Integer> touched = refusedSlots.computeIfAbsent(key, k -> new java.util.HashSet<>());
        slots.forEach(slot -> touched.add(slot.idx()));
        try {
            recovery.hold(key.owner(), key.scope(), withoutStored(key.owner(), key.scope(), slots, touched),
                    RecoveryFile.Reason.CONFLICT, known.getOrDefault(key, -1L), System.currentTimeMillis());
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not write " + RecoveryFile.NAME + ". This gear is in memory only: "
                    + key.owner() + "/" + key.scope() + " " + slots, e);
        }
    }

    // A refused change holds the whole contents of its slots: leave out the pieces the table has anyway, or
    // handing the rest back would copy them. A piece may have moved between slots, so every slot the refused
    // changes touched counts, but no other: the same plain armor in an untouched slot is a different piece.
    private List<RecoveryFile.StoredSlot> withoutStored(UUID owner, String scope, List<RecoveryFile.StoredSlot> slots,
                                                        java.util.Set<Integer> touched) {
        if (slots.stream().allMatch(slot -> slot.armor().isBlank())) {
            return slots;
        }
        List<String> there = new ArrayList<>();
        try (Connection c = database.dataSource().getConnection()) {
            for (RecoveryFile.StoredSlot row : readRows(c, owner, scope)) {
                if (touched.contains(row.idx()) && row.armor() != null && !row.armor().isBlank()) {
                    there.add(row.armor());
                }
            }
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Could not compare the held gear of " + owner + "/" + scope
                    + " with the database; check it for pieces the wardrobe still has.", e);
            return slots;
        }
        List<String> armor = new ArrayList<>();
        for (RecoveryFile.StoredSlot slot : slots) {
            armor.add(there.remove(slot.armor()) ? "" : slot.armor());
        }
        List<ItemStack> pieces = new ArrayList<>();
        there.forEach(row -> pieces.addAll(pieces(row)));
        List<RecoveryFile.StoredSlot> out = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            RecoveryFile.StoredSlot slot = slots.get(i);
            out.add(new RecoveryFile.StoredSlot(slot.idx(), withoutPieces(armor.get(i), pieces), slot.firstWorn(),
                    slot.active(), slot.name()));
        }
        return out;
    }

    private static List<ItemStack> pieces(String armor) {
        try {
            return java.util.Arrays.stream(ItemCodec.decode(armor)).filter(java.util.Objects::nonNull).toList();
        } catch (RuntimeException damaged) {
            return List.of();
        }
    }

    // each piece in {@code there} accounts for one piece only
    private static String withoutPieces(String armor, List<ItemStack> there) {
        if (armor.isBlank() || there.isEmpty()) {
            return armor;
        }
        try {
            ItemStack[] pieces = ItemCodec.decode(armor);
            for (int i = 0; i < pieces.length; i++) {
                if (pieces[i] != null && there.remove(pieces[i])) {
                    pieces[i] = null;
                }
            }
            return new ArmorSet(pieces).isEmpty() ? "" : ItemCodec.encode(pieces);
        } catch (RuntimeException damaged) {
            return armor;
        }
    }

    private static List<RecoveryFile.StoredSlot> stored(List<SlotWrite> slots) {
        return slots.stream().map(WardrobeStorage::stored).toList();
    }

    private static RecoveryFile.StoredSlot stored(SlotWrite w) {
        boolean bare = w.active() || w.set() == null || w.set().isEmpty();
        return new RecoveryFile.StoredSlot(w.idx(), bare ? "" : ItemCodec.encode(w.set().pieces()),
                Math.max(0, w.firstWorn()), w.active(), w.name() == null || w.name().isBlank() ? null : w.name());
    }

    // before any player can load a wardrobe: the changes the last run could not store
    private void replayUnsaved() throws SQLException, IOException {
        for (RecoveryFile.Unsaved entry : recovery.unsaved()) {
            String who = entry.owner() + "/" + entry.scope();
            RecoveryFile.Reason refused = null;
            if (!entry.playerSaved()) {
                refused = RecoveryFile.Reason.UNCONFIRMED;
            } else {
                try {
                    if (writeIfVersion(entry.owner(), entry.scope(), entry.version(), entry.slots(), null, new Attempt()) < 0) {
                        refused = RecoveryFile.Reason.CONFLICT;
                    }
                } catch (SQLException e) {
                    if (SqlFailures.isOutage(e)) {
                        throw e;                 // nothing is dropped: the file stays for the next start
                    }
                    plugin.getLogger().log(Level.SEVERE, "The database refused the unsaved changes of " + who, e);
                    refused = RecoveryFile.Reason.REFUSED;
                }
            }
            recovery.resolve(entry, refused == null ? List.of()
                    : withoutStored(entry.owner(), entry.scope(), entry.slots(),
                            entry.slots().stream().map(RecoveryFile.StoredSlot::idx)
                                    .collect(java.util.stream.Collectors.toSet())), refused, System.currentTimeMillis());
            if (refused == null) {
                plugin.getLogger().info("Stored the wardrobe changes of " + who + " that the last run could not save.");
            } else {
                plugin.getLogger().warning("The wardrobe changes of " + who + " from the last run were not stored ("
                        + refused + "). Any gear in them is listed by /wardrobe failed.");
            }
        }
    }

    /** Remember a move of whole wardrobes, across a restart if need be, until {@link #runMoves} has done it. */
    public void addMove(RecoveryFile.Move move) {
        try {
            recovery.addMove(move);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not write " + RecoveryFile.NAME + "; this wardrobe move is"
                    + " remembered only until the server stops: " + move, e);
        }
    }

    public List<RecoveryFile.Move> moves() {
        return recovery.moves();
    }

    /**
     * Carry out these remembered moves. One whose wardrobes still have a failed write waits for the next call.
     * The caller must have dropped every live copy of the wardrobes involved. Writer thread.
     */
    public void runMoves(List<RecoveryFile.Move> moves, java.util.function.ObjIntConsumer<RecoveryFile.Move> done) {
        for (RecoveryFile.Move move : moves) {
            if (!recovery.moves().contains(move)) {
                continue;                        // done by a call queued before this one
            }
            UnsavedWrites.Key from = new UnsavedWrites.Key(move.fromOwner(), move.fromScope());
            UnsavedWrites.Key to = move.isDelete() ? from : new UnsavedWrites.Key(move.toOwner(), move.toScope());
            if (gaveUp || unsaved.contains(from) || unsaved.contains(to)) {
                continue;
            }
            try {
                int sets = from.equals(to) && !move.isDelete() ? 0 : move(from, move.isDelete() ? null : to);
                known.remove(from);
                known.remove(to);
                recovery.moveDone(move);
                if (sets > 0) {
                    plugin.getLogger().info(move.isDelete()
                            ? "Deleted " + sets + " wardrobe slot(s) of " + from.owner() + "/" + from.scope() + "."
                            : "Moved " + sets + " saved set(s) from " + from.owner() + "/" + from.scope() + " to "
                                    + to.owner() + "/" + to.scope() + ".");
                }
                done.accept(move, sets);
            } catch (SQLException | IOException e) {
                plugin.getLogger().log(Level.SEVERE, "Could not finish a wardrobe move, trying again later: " + move, e);
            }
        }
    }

    // rows are moved as they are, a damaged one included. A worn set's armor was on the player and is not ours to move.
    private int move(UnsavedWrites.Key from, UnsavedWrites.Key to) throws SQLException {
        return db.inTransaction(tx -> {
            Connection c = tx.connection();
            List<RecoveryFile.StoredSlot> rows = readRows(c, from.owner(), from.scope());
            if (rows.isEmpty()) {
                return 0;
            }
            // in a fixed order, so two servers moving at once can't lock each other out
            List<UnsavedWrites.Key> keys = new ArrayList<>(to == null ? List.of(from) : List.of(from, to));
            keys.sort(java.util.Comparator.comparing(k -> k.owner() + "/" + k.scope()));
            for (UnsavedWrites.Key key : keys) {
                setVersion(c, key.owner(), key.scope(), lockVersion(tx, key.owner(), key.scope()) + 1);
            }
            rows = readRows(c, from.owner(), from.scope());
            java.util.Set<Integer> taken = new java.util.HashSet<>();
            if (to != null) {
                readRows(c, to.owner(), to.scope()).forEach(row -> taken.add(row.idx()));
            }
            int moved = 0;
            int next = 0;
            for (RecoveryFile.StoredSlot row : rows) {
                if (to == null || row.active() || row.armor() == null || row.armor().isBlank()) {
                    deleteRow(c, from.owner(), from.scope(), row.idx());
                    moved += to == null ? 1 : 0;
                    continue;
                }
                while (taken.contains(next)) {
                    next++;
                }
                if (next >= MAX_SLOTS) {
                    throw new SQLException("no free wardrobe slot left for " + to.owner() + "/" + to.scope());
                }
                try (PreparedStatement st = c.prepareStatement("UPDATE wardrobe_sets SET owner = ?, scope = ?, idx = ?"
                        + " WHERE owner = ? AND scope = ? AND idx = ?")) {
                    st.setString(1, to.owner().toString());
                    st.setString(2, to.scope());
                    st.setInt(3, next);
                    st.setString(4, from.owner().toString());
                    st.setString(5, from.scope());
                    st.setInt(6, row.idx());
                    st.executeUpdate();
                }
                taken.add(next);
                moved++;
            }
            return moved;
        });
    }

    private static long readVersion(Connection c, UUID owner, String scope, String lockSuffix) throws SQLException {
        try (PreparedStatement st = c.prepareStatement(
                "SELECT version FROM wardrobe_versions WHERE owner = ? AND scope = ?" + lockSuffix)) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /**
     * Write several slots in one transaction, so an equip's two slots commit together or not at all.
     * Nothing is written when another server changed the wardrobe since this one loaded it. Call on the
     * writer thread; callers must not treat anything but SAVED as success.
     */
    SaveResult saveAll(UUID owner, String scope, List<SlotWrite> slots) {
        UnsavedWrites.Key key = new UnsavedWrites.Key(owner, scope);
        Long expected = known.get(key);
        if (expected == null) {
            plugin.getLogger().severe("Wardrobe " + owner + "/" + scope + " was saved without being loaded on this"
                    + " server; the write was refused: " + describe(slots));
            return SaveResult.CONFLICT;
        }
        if (gaveUp) {
            unsaved.add(key);
            return SaveResult.FAILED;
        }
        List<RecoveryFile.StoredSlot> rows = stored(slots);
        Attempt attempt = new Attempt();
        try {
            long saved = writeIfVersion(owner, scope, expected, rows, maybeWritten.get(key), attempt);
            if (saved < 0) {
                // SEVERE with the refused contents, so an admin can put the gear back by hand
                plugin.getLogger().severe("Wardrobe " + owner + "/" + scope + " was changed on another server since"
                        + " it was loaded here; these slots were not saved over it: " + describe(slots));
                return SaveResult.CONFLICT;
            }
            known.put(key, saved);
            maybeWritten.remove(key);
            return SaveResult.SAVED;
        } catch (Exception e) {
            // SEVERE, not WARNING: until this lands, real gear exists only in memory and the recovery file
            plugin.getLogger().log(Level.SEVERE, "Failed to save wardrobe slots for " + owner + "/" + scope
                    + "; they are kept in " + RecoveryFile.NAME + " and tried again.", e);
            unsaved.add(key);
            if (attempt.base >= 0) {             // it got as far as writing, so it may have committed
                known.put(key, attempt.base);
                maybeWritten.put(key, rows);
            }
            if (draining && e instanceof SQLException sql && SqlFailures.isOutage(sql)) {
                gaveUp = true;
            }
            return SaveResult.FAILED;
        }
    }

    private static final class Attempt {
        private long base = -1;                  // the version the write was made on, once it got that far
    }

    /**
     * Returns the new version, or -1 when the wardrobe is no longer at the expected one.
     *
     * @param maybeWritten an earlier write on the expected version that failed without a clear answer; when it
     *                     turns out to have committed, this one continues from there. May be null.
     */
    private long writeIfVersion(UUID owner, String scope, long expected, List<RecoveryFile.StoredSlot> slots,
                                List<RecoveryFile.StoredSlot> maybeWritten, Attempt attempt) throws SQLException {
        return db.inTransaction(tx -> {
            Connection c = tx.connection();
            long current = lockVersion(tx, owner, scope);
            if (current == expected + 1) {
                List<RecoveryFile.StoredSlot> rows = readRows(c, owner, scope);
                if (holds(rows, slots)) {
                    return current;              // this very write committed, but the answer got lost
                }
                if (maybeWritten == null || !holds(rows, maybeWritten)) {
                    return -1L;
                }
            } else if (current != expected) {
                return -1L;
            }
            attempt.base = current;
            for (RecoveryFile.StoredSlot slot : slots) {
                write(c, owner, scope, slot);
            }
            setVersion(c, owner, scope, current + 1);
            return current + 1;
        });
    }

    private static boolean holds(List<RecoveryFile.StoredSlot> rows, List<RecoveryFile.StoredSlot> slots) {
        for (RecoveryFile.StoredSlot slot : slots) {
            boolean found = rows.contains(slot);
            if (!found && !(isBlank(slot) && rows.stream().noneMatch(row -> row.idx() == slot.idx()))) {
                return false;
            }
        }
        return true;
    }

    private static long lockVersion(com.mystipixel.royalcommon.storage.Tx tx, UUID owner, String scope)
            throws SQLException {
        try (PreparedStatement st = tx.connection().prepareStatement(tx.dialect().insertIgnore()
                + " INTO wardrobe_versions (owner, scope, version) VALUES (?, ?, 0)")) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            st.executeUpdate();
        }
        return readVersion(tx.connection(), owner, scope, tx.dialect().forUpdate());
    }

    private static void setVersion(Connection c, UUID owner, String scope, long version) throws SQLException {
        try (PreparedStatement st = c.prepareStatement(
                "UPDATE wardrobe_versions SET version = ? WHERE owner = ? AND scope = ?")) {
            st.setLong(1, version);
            st.setString(2, owner.toString());
            st.setString(3, scope);
            st.executeUpdate();
        }
    }

    private static String describe(List<SlotWrite> slots) {
        StringBuilder out = new StringBuilder();
        for (SlotWrite w : slots) {
            boolean empty = w.set() == null || w.set().isEmpty();
            out.append("[slot ").append(w.idx() + 1)
                    .append(w.active() ? " worn" : "")
                    .append(empty ? " empty" : " armor=" + ItemCodec.encode(w.set().pieces()))
                    .append(']');
        }
        return out.toString();
    }

    // an empty, never-worn, inactive, unnamed slot needs no row; a named empty slot keeps its row
    private static boolean isBlank(RecoveryFile.StoredSlot w) {
        return !w.active() && w.armor().isBlank() && w.firstWorn() <= 0 && w.name() == null;
    }

    private static void deleteRow(Connection c, UUID owner, String scope, int idx) throws SQLException {
        try (PreparedStatement st = c.prepareStatement(
                "DELETE FROM wardrobe_sets WHERE owner = ? AND scope = ? AND idx = ?")) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            st.setInt(3, idx);
            st.executeUpdate();
        }
    }

    private void write(Connection c, UUID owner, String scope, RecoveryFile.StoredSlot w) throws SQLException {
        if (isBlank(w)) {
            deleteRow(c, owner, scope, w.idx());
            return;
        }
        String sql = "INSERT INTO wardrobe_sets (owner, scope, idx, armor, first_worn, active, set_name)"
                + " VALUES (?,?,?,?,?,?,?) " + (database.dialect() == Dialect.MYSQL
                ? "ON DUPLICATE KEY UPDATE armor=VALUES(armor), first_worn=VALUES(first_worn), "
                + "active=VALUES(active), set_name=VALUES(set_name)"
                : "ON CONFLICT(owner, scope, idx) DO UPDATE SET armor=excluded.armor, "
                + "first_worn=excluded.first_worn, active=excluded.active, set_name=excluded.set_name");
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setString(1, owner.toString());
            st.setString(2, scope);
            st.setInt(3, w.idx());
            st.setString(4, w.armor());
            st.setLong(5, w.firstWorn());
            st.setInt(6, w.active() ? 1 : 0);
            st.setString(7, w.name());
            st.executeUpdate();
        }
    }

    /**
     * Drain queued writes BEFORE closing the pool, so a shutdown never discards a committed action. What the
     * database would not take goes to the recovery file.
     *
     * @param playersAlwaysSaved the server's own shutdown saves every player's inventory
     */
    public void shutdown(boolean playersAlwaysSaved) {
        this.playersAlwaysSaved = playersAlwaysSaved;
        keepEverything = true;
        draining = true;
        if (writer != null) {
            writer.shutdown();
            try {
                boolean done = writer.awaitTermination(2, TimeUnit.SECONDS);
                if (!done) {
                    writeRecovery();             // the server may be killed while this waits for the database
                    // longer than one connection attempt; after a failed one the rest of the queue is skipped
                    done = writer.awaitTermination(13, TimeUnit.SECONDS);
                }
                if (!done) {
                    gaveUp = true;
                    writer.shutdownNow();
                    // a wait for a locked SQLite file can't be interrupted; it ends within 5 s
                    writer.awaitTermination(6, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            writeRecovery();                     // also drops what was still queued at an earlier write
            if (!writes.isEmpty()) {
                plugin.getLogger().severe("The database did not take every wardrobe change. The rest is kept in "
                        + RecoveryFile.NAME + " for the next start.");
            }
        }
        if (database != null) {
            database.close();
        }
    }
}
