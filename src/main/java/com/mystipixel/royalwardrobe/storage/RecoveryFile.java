package com.mystipixel.royalwardrobe.storage;

import com.mystipixel.royalcommon.config.BadYamlException;
import com.mystipixel.royalcommon.config.DataFile;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * {@code unsaved-wardrobes.yml}: what must outlive a stop while the database is unreachable.
 *
 * <ul>
 *   <li>{@code unsaved}: slot changes the table never got. Written into it at the next start.</li>
 *   <li>{@code held}: gear that can't be put back automatically. An admin decides, with {@code /wardrobe failed}.</li>
 *   <li>{@code moves}: whole wardrobes to move or delete because a profile changed hands.</li>
 * </ul>
 *
 * The file exists only while there is something in it. Thread-safe.
 */
public final class RecoveryFile {

    static final String NAME = "unsaved-wardrobes.yml";

    /** Why gear is held. CONFLICT: the wardrobe has newer data. UNCONFIRMED: the player's own save may be older. */
    public enum Reason { CONFLICT, UNCONFIRMED, REFUSED }

    /** One slot as the table stores it: armor already encoded, blank for none. */
    record StoredSlot(int idx, String armor, long firstWorn, boolean active, String name) {
    }

    record Unsaved(UUID owner, String scope, long version, boolean playerSaved, List<StoredSlot> slots) {
    }

    /** Gear from one slot, waiting for an admin. {@code version} is the wardrobe's when the change was made. */
    public record Held(int id, UUID owner, String scope, int idx, String armor, Reason reason, long version, long time) {
    }

    /** Move every set of one wardrobe to another, or delete them when {@code toOwner} is null. */
    public record Move(UUID fromOwner, String fromScope, UUID toOwner, String toScope) {
        boolean isDelete() {
            return toOwner == null;
        }
    }

    private final DataFile file;
    private List<Unsaved> unsaved = List.of();
    private final List<Held> held = new ArrayList<>();
    private final List<Move> moves = new ArrayList<>();
    // never used twice while the server runs: an admin may act on a list from a minute ago
    private int nextId = 1;

    RecoveryFile(DataFile file) {
        this.file = file;
    }

    synchronized void load() throws BadYamlException, IOException {
        YamlConfiguration yaml = file.load();
        held.clear();
        moves.clear();
        List<Unsaved> read = new ArrayList<>();
        try {
            for (Map<?, ?> map : yaml.getMapList("unsaved")) {
                List<StoredSlot> slots = new ArrayList<>();
                for (Object slot : (List<?>) map.get("slots")) {
                    Map<?, ?> s = (Map<?, ?>) slot;
                    slots.add(new StoredSlot(number(s, "slot").intValue() - 1, text(s, "armor"),
                            number(s, "first-worn").longValue(), Boolean.TRUE.equals(s.get("worn")),
                            s.get("name") == null ? null : text(s, "name")));
                }
                read.add(new Unsaved(uuid(map, "owner"), text(map, "scope"), number(map, "version").longValue(),
                        Boolean.TRUE.equals(map.get("player-saved")), slots));
            }
            for (Map<?, ?> map : yaml.getMapList("held")) {
                held.add(new Held(number(map, "id").intValue(), uuid(map, "owner"), text(map, "scope"),
                        number(map, "slot").intValue() - 1, text(map, "armor"), Reason.valueOf(text(map, "reason")),
                        number(map, "version").longValue(), number(map, "time").longValue()));
            }
            nextId = Math.max(yaml.getInt("next-id", 1), held.stream().mapToInt(Held::id).max().orElse(0) + 1);
            for (Map<?, ?> map : yaml.getMapList("moves")) {
                boolean delete = map.get("to-owner") == null;
                moves.add(new Move(uuid(map, "from-owner"), text(map, "from-scope"),
                        delete ? null : uuid(map, "to-owner"), delete ? null : text(map, "to-scope")));
            }
        } catch (RuntimeException malformed) {
            // hand-edited: starting without it would drop somebody's gear
            throw new IOException(NAME + ": an entry is not readable (" + malformed + "); fix or remove it."
                    + " The previous copy is " + file.backup().getName(), malformed);
        }
        unsaved = read;
    }

    private static String text(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            throw new IllegalArgumentException("no " + key);
        }
        return value.toString();
    }

    private static Number number(Map<?, ?> map, String key) {
        if (map.get(key) instanceof Number number) {
            return number;
        }
        throw new IllegalArgumentException(key + " is not a number");
    }

    private static UUID uuid(Map<?, ?> map, String key) {
        return UUID.fromString(text(map, key));
    }

    synchronized List<Unsaved> unsaved() {
        return unsaved;
    }

    synchronized void replaceUnsaved(List<Unsaved> now) throws IOException {
        if (unsaved.isEmpty() && now.isEmpty()) {
            return;
        }
        unsaved = List.copyOf(now);
        save();
    }

    public synchronized List<Held> held() {
        return List.copyOf(held);
    }

    /**
     * An entry from the last run is dealt with: off the list, and {@code gear} held if it was not stored
     * ({@code notStored} is null when it was). One write to disk.
     */
    synchronized void resolve(Unsaved entry, List<StoredSlot> gear, Reason notStored, long time) throws IOException {
        List<Unsaved> rest = new ArrayList<>(unsaved);
        rest.remove(entry);
        unsaved = List.copyOf(rest);
        if (notStored != null) {
            addHeld(entry.owner(), entry.scope(), gear, notStored, entry.version(), time);
        }
        save();
    }

    /** Hold the gear in these slots, blank ones included: they replace what an earlier refused change left there. */
    synchronized void hold(UUID owner, String scope, List<StoredSlot> slots, Reason reason, long version, long time)
            throws IOException {
        if (addHeld(owner, scope, slots, reason, version, time)) {
            save();
        }
    }

    private boolean addHeld(UUID owner, String scope, List<StoredSlot> slots, Reason reason, long version, long time) {
        boolean added = false;
        for (StoredSlot slot : slots) {
            // clicks made before the first refusal came back: each holds the slot's whole contents
            added |= reason == Reason.CONFLICT && version >= 0 && held.removeIf(old -> old.reason() == reason
                    && old.version() == version && old.idx() == slot.idx() && old.owner().equals(owner)
                    && old.scope().equals(scope));
            if (!slot.armor().isBlank()) {
                held.add(new Held(nextId++, owner, scope, slot.idx(), slot.armor(), reason, version, time));
                added = true;
            }
        }
        return added;
    }

    /**
     * Take one held entry off the list. The caller may hand the gear out only when this returns it: by then
     * the entry is gone from the file too, so it can't be handed out twice.
     */
    public synchronized Held takeHeld(int id) throws IOException {
        for (Held entry : held) {
            if (entry.id() == id) {
                held.remove(entry);
                try {
                    save();
                } catch (IOException e) {
                    held.add(entry);
                    throw e;
                }
                return entry;
            }
        }
        return null;
    }

    synchronized List<Move> moves() {
        return List.copyOf(moves);
    }

    synchronized boolean hasMoves(Predicate<Move> matching) {
        return moves.stream().anyMatch(matching);
    }

    synchronized void addMove(Move move) throws IOException {
        if (!moves.contains(move)) {
            moves.add(move);
            save();
        }
    }

    synchronized void moveDone(Move move) throws IOException {
        if (moves.remove(move)) {
            save();
        }
    }

    // called with the lock held; keeps the lists in memory when it fails, so the next save has them
    private void save() throws IOException {
        if (unsaved.isEmpty() && held.isEmpty() && moves.isEmpty()) {
            java.nio.file.Files.deleteIfExists(file.file().toPath());
            java.nio.file.Files.deleteIfExists(file.backup().toPath());
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of("Written by RoyalWardrobe. Gear the database has not got; do not edit while the",
                "server runs. 'unsaved' is stored at the next start, 'held' is listed by /wardrobe failed."));
        if (!unsaved.isEmpty()) {
            yaml.set("unsaved", unsaved.stream().map(RecoveryFile::map).toList());
        }
        if (!held.isEmpty()) {
            yaml.set("next-id", nextId);
            yaml.set("held", held.stream().map(RecoveryFile::map).toList());
        }
        if (!moves.isEmpty()) {
            yaml.set("moves", moves.stream().map(RecoveryFile::map).toList());
        }
        file.save(yaml);
    }

    private static Map<String, Object> map(Unsaved entry) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("owner", entry.owner().toString());
        map.put("scope", entry.scope());
        map.put("version", entry.version());
        map.put("player-saved", entry.playerSaved());
        List<Map<String, Object>> slots = new ArrayList<>();
        for (StoredSlot slot : entry.slots()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("slot", slot.idx() + 1);
            s.put("worn", slot.active());
            s.put("first-worn", slot.firstWorn());
            if (slot.name() != null) {
                s.put("name", slot.name());
            }
            s.put("armor", slot.armor());
            slots.add(s);
        }
        map.put("slots", slots);
        return map;
    }

    private static Map<String, Object> map(Held entry) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", entry.id());
        map.put("owner", entry.owner().toString());
        map.put("scope", entry.scope());
        map.put("slot", entry.idx() + 1);
        map.put("reason", entry.reason().name());
        map.put("version", entry.version());
        map.put("time", entry.time());
        map.put("armor", entry.armor());
        return map;
    }

    private static Map<String, Object> map(Move move) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("from-owner", move.fromOwner().toString());
        map.put("from-scope", move.fromScope());
        if (!move.isDelete()) {
            map.put("to-owner", move.toOwner().toString());
            map.put("to-scope", move.toScope());
        }
        return map;
    }
}
