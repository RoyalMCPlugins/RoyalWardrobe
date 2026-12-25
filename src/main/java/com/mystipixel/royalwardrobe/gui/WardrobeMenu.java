package com.mystipixel.royalwardrobe.gui;

import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.gui.menu.ItemSpec;
import com.mystipixel.royalwardrobe.hooks.ArmorRequirements;
import com.mystipixel.royalwardrobe.message.MessageManager;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage;
import com.mystipixel.royalwardrobe.util.Text;
import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeActions;
import com.mystipixel.royalwardrobe.wardrobe.WardrobeData;
import com.mystipixel.royalwardrobe.api.WardrobeEquipEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The wardrobe GUI: each column is one armor set (four piece slots, helmet to boots, with a control dye
 * below) and the bottom row is navigation. Layout and items come from {@code gui/wardrobe.yml}.
 *
 * <p>The active set lives on the player, so its column mirrors their armor and is locked. Every action
 * moves items, never copies them.
 */
public final class WardrobeMenu {

    private static final int SIZE = 54;
    private static final int DYE_ROW = 4;
    private static final int NAV_ROW = 5;

    private final RoyalWardrobePlugin plugin;
    private final TextInput textInput;
    private final SwapRules swapRules;
    private FileConfiguration gui;
    private int columns;
    private int pages;
    // parsed once per reload, so a misplaced entry is reported once rather than on every click
    private List<Button> buttons = List.of();
    private int previousSlot;
    private int nextSlot;
    private int closeSlot;
    private final ArmorRequirements requirements;
    // the menu is rebuilt on every click; specs and placeholder-free items are parsed once per reload
    private final Map<String, ItemSpec> specs = new HashMap<>();
    private final Map<String, ItemStack> fixedItems = new HashMap<>();

    public WardrobeMenu(RoyalWardrobePlugin plugin, TextInput textInput, SwapRules swapRules) {
        this.plugin = plugin;
        this.swapRules = swapRules;
        this.textInput = textInput;
        this.requirements = new ArmorRequirements(plugin.getServer(), plugin.getLogger());
        reload();
    }

    public void reload() {
        this.gui = plugin.gui();
        swapRules.configure(plugin.getConfig().getConfigurationSection("swapping"));
        this.columns = Math.max(1, Math.min(9, gui.getInt("columns-per-page", 9)));
        this.pages = Math.max(1, gui.getInt("pages", 2));
        int base = NAV_ROW * 9;
        this.previousSlot = navSlot("previous", base);
        this.nextSlot = navSlot("next", base + 8);
        this.closeSlot = navSlot("close", base + 4);
        this.buttons = parseButtons();
        specs.clear();
        fixedItems.clear();
        requirements.reload();
    }

    public int capacity() {
        return columns * pages;
    }

    // more than the configured pages when sets are stored past a shrunk menu; those render locked
    private int pagesFor(WardrobeData data) {
        return Math.max(pages, (data.capacity() + columns - 1) / columns);
    }

    /**
     * {@code slots.default}, raised by the highest {@code <slots.permission>.<n>} the player holds
     * ({@code .*} grants the maximum), clamped to the menu's capacity.
     */
    public int allowedSlots(Player player) {
        int max = Math.min(capacity(), plugin.getConfig().getInt("slots.max", capacity()));
        int allowed = Math.max(0, plugin.getConfig().getInt("slots.default", 1));
        String prefix = plugin.getConfig().getString("slots.permission", "royalwardrobe.slots")
                .toLowerCase(Locale.ROOT) + ".";
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            if (!info.getValue()) {
                continue;
            }
            String perm = info.getPermission().toLowerCase(Locale.ROOT);
            if (!perm.startsWith(prefix)) {
                continue;
            }
            String suffix = perm.substring(prefix.length());
            if (suffix.equals("*")) {
                return max;
            }
            try {
                allowed = Math.max(allowed, Integer.parseInt(suffix));
            } catch (NumberFormatException notANumber) {
                // e.g. royalwardrobe.slots.something
            }
        }
        return Math.max(0, Math.min(allowed, max));
    }

    public void open(Player player) {
        withSession(player, session -> {
            // resolved once per open, so the layout can't shift mid-session if perms change
            int allowed = allowedSlots(player);
            openPage(player, new WardrobeHolder(player.getUniqueId(), session.scope(), session.data(), 0, allowed), 0);
            playSound(player, "open");
        });
    }

    // an unreadable wardrobe is refused, not shown empty: storing into a "free" slot would overwrite the real set
    private void withSession(Player player, java.util.function.Consumer<WardrobeSessions.Session> action) {
        String scope = plugin.scopes().scopeFor(player);
        if (scope == null) {
            // between profiles: falling back to the shared wardrobe would carry gear across profiles
            playSound(player, "fail");
            switch (plugin.scopes().whyClosed(player)) {
                case NO_PROFILE -> message(player, "no-profile");
                case MOVING -> message(player, "wardrobe-moving");
                case UNAVAILABLE -> message(player, "wardrobe-unavailable");
            }
            return;
        }
        if (player.isDead()) {
            return;                              // gear put on a dead body is lost on respawn
        }
        if (plugin.sessions().hasUnsavedWrites(player.getUniqueId(), scope)
                || isSavingSlowly(player.getUniqueId(), scope)) {
            playSound(player, "fail");
            message(player, "save-pending");
            return;
        }
        plugin.sessions().with(player, scope, capacity(), action, failure -> {
            if (failure == WardrobeSessions.LoadFailure.DEAD) {
                return;
            }
            playSound(player, "fail");
            switch (failure) {
                case BUSY -> message(player, "load-busy");
                case SAVE_PENDING -> message(player, "save-pending");
                case PROFILE_CHANGED -> message(player, "profile-changed");
                default -> message(player, "load-failed");
            }
        });
    }

    // a database that stopped answering: every further move would only be more gear waiting on it
    private boolean isSavingSlowly(UUID owner, String scope) {
        return plugin.storage().isSavingSlowly(owner, scope);
    }

    private void openPage(Player player, WardrobeHolder holder, int page) {
        holder.setPage(page);
        Inventory inv = plugin.getServer().createInventory(holder, SIZE,
                Text.of(title(page, pagesFor(holder.data()))));
        holder.setInventory(inv);
        render(player, holder);
        player.openInventory(inv);
    }

    private String title(int page, int totalPages) {
        return gui.getString("title")
                .replace("%page%", Integer.toString(page + 1))
                .replace("%pages%", Integer.toString(totalPages));
    }

    /** Whether {@code slot} is one of the grid's gear or dye slots, which buttons must not cover. */
    static boolean inGrid(int slot, int columns) {
        return slot >= 0 && slot / 9 <= DYE_ROW && slot % 9 < columns;
    }

    private record Button(int index, String spec, List<String> lore, List<Map<?, ?>> effects) {
    }

    private List<Button> parseButtons() {
        List<Button> out = new ArrayList<>();
        List<Map<?, ?>> raw = gui.getMapList("buttons");
        for (int i = 0; i < raw.size(); i++) {
            Map<?, ?> entry = raw.get(i);
            Object item = entry.get("item");
            if (item == null) {
                plugin.getLogger().warning("Button " + i + " in the wardrobe menu has no 'item:', skipping.");
                continue;
            }
            int index = slotIndexOf(entry, -1);
            if (index < 0 || index >= SIZE) {
                plugin.getLogger().warning("Button " + i + " in the wardrobe menu has no valid row/column"
                        + " or slot, skipping.");
                continue;
            }
            if (inGrid(index, columns)) {
                // drawn over a gear slot it would hide a stored piece, so it is left out
                plugin.getLogger().warning("Button " + i + " sits at slot " + index + ", on a gear slot of the"
                        + " wardrobe grid, skipping. Put it on the bottom row or in a column past columns-per-page.");
                continue;
            }
            List<String> lore = new ArrayList<>();
            Object rawLore = entry.get("lore");
            if (rawLore instanceof List<?> list) {
                for (Object line : list) {
                    lore.add(String.valueOf(line));
                }
            }
            List<Map<?, ?>> effects = new ArrayList<>();
            Object rawClick = entry.get("left-click");
            if (rawClick instanceof List<?> list) {
                for (Object effect : list) {
                    if (effect instanceof Map<?, ?> map) {
                        effects.add(map);
                    }
                }
            }
            out.add(new Button(index, String.valueOf(item), lore, effects));
        }
        return out;
    }

    private List<Map<?, ?>> clickEffects(String path) {
        List<Map<?, ?>> out = new ArrayList<>();
        for (Map<?, ?> effect : gui.getMapList(path + ".left-click")) {
            out.add(effect);
        }
        return out;
    }

    // row/column (1-indexed) or a raw slot
    private static int slotIndexOf(Map<?, ?> entry, int def) {
        Object row = entry.get("row");
        Object column = entry.get("column");
        if (row instanceof Number r && column instanceof Number c) {
            int index = (r.intValue() - 1) * 9 + (c.intValue() - 1);
            if (c.intValue() >= 1 && c.intValue() <= 9 && index >= 0) {
                return index;
            }
        }
        Object slot = entry.get("slot");
        return slot instanceof Number n ? n.intValue() : def;
    }

    // same effect ids as the other Royal menus; false when none are configured, so the caller falls back
    private boolean runEffects(Player player, List<Map<?, ?>> effects) {
        if (effects == null || effects.isEmpty()) {
            return false;
        }
        for (Map<?, ?> effect : effects) {
            String id = String.valueOf(effect.get("id")).toLowerCase(Locale.ROOT);
            Object args = effect.get("args");
            Map<?, ?> a = args instanceof Map<?, ?> m ? m : Map.of();
            switch (id) {
                case "close", "close_inventory" -> player.closeInventory();
                case "message" -> player.sendMessage(Text.of(arg(a, "message")));
                // next tick: opening another plugin's menu from inside this click event is unreliable
                case "player_command" -> {
                    String command = arg(a, "command");
                    plugin.getServer().getScheduler().runTask(plugin, () -> player.performCommand(command));
                }
                case "console_command" -> plugin.getServer().dispatchCommand(
                        plugin.getServer().getConsoleSender(),
                        arg(a, "command").replace("%player%", player.getName()));
                case "play_sound" -> playRawSound(player, arg(a, "sound"),
                        toFloat(a.get("volume"), 1f), toFloat(a.get("pitch"), 1f));
                default -> plugin.getLogger().warning("Unknown click id '" + id + "' in the wardrobe menu.");
            }
        }
        return true;
    }

    private void playRawSound(Player player, String name, float volume, float pitch) {
        if (name == null || name.isBlank()) {
            return;
        }
        playNamedSound(player, name, volume, pitch);
    }

    // BLOCK_CHEST_OPEN -> block.chest.open
    private static Map<String, String> soundKeys;
    private final java.util.Set<String> unknownSounds = new java.util.HashSet<>();

    // accepts BLOCK_CHEST_OPEN or a namespaced key (minecraft:block.chest.open, or a resource pack's own)
    private void playNamedSound(Player player, String name, float volume, float pitch) {
        String key;
        if (name.indexOf('.') >= 0 || name.indexOf(':') >= 0) {
            key = name.toLowerCase(Locale.ROOT);
        } else {
            key = soundKeys().get(name.toUpperCase(Locale.ROOT));
            if (key == null) {
                if (unknownSounds.add(name)) {
                    plugin.getLogger().warning("Unknown sound in the wardrobe menu: " + name);
                }
                return;
            }
        }
        player.playSound(player.getLocation(), key, volume, pitch);
    }

    private static Map<String, String> soundKeys() {
        if (soundKeys == null) {
            Map<String, String> keys = new HashMap<>();
            io.papermc.paper.registry.RegistryAccess.registryAccess()
                    .getRegistry(io.papermc.paper.registry.RegistryKey.SOUND_EVENT)
                    .keyStream()
                    .forEach(key -> keys.put(key.getKey().toUpperCase(Locale.ROOT).replace('.', '_'), key.asString()));
            soundKeys = keys;
        }
        return soundKeys;
    }

    private static String arg(Map<?, ?> args, String key) {
        Object value = args.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static float toFloat(Object value, float def) {
        return value instanceof Number n ? n.floatValue() : def;
    }

    public void render(Player player, WardrobeHolder holder) {
        Inventory inv = holder.getInventory();
        if (inv == null) {
            return;                              // command-driven session with no open menu
        }
        ItemStack navFiller = item("nav.filler", null, Map.of());
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, navFiller.clone());
        }

        WardrobeData data = holder.data();
        int page = holder.page();
        for (int c = 0; c < columns; c++) {
            int setIndex = page * columns + c;
            if (setIndex >= data.capacity()) {
                break;
            }
            boolean active = data.activeIndex() == setIndex;
            boolean locked = holder.isLocked(setIndex);
            if (data.isCorrupt(setIndex)) {
                // never show an unreadable row as an empty slot to fill
                for (int row = 0; row < ArmorSet.SIZE; row++) {
                    inv.setItem(c + row * 9, item("corrupt-slot.item", null, Map.of()));
                }
                inv.setItem(c + DYE_ROW * 9, item("dye.corrupt.item", "dye.corrupt.lore",
                        Map.of("number", Integer.toString(setIndex + 1))));
                continue;
            }
            ArmorSet set = active ? wornSet(player) : data.set(setIndex);
            for (int row = 0; row < ArmorSet.SIZE; row++) {
                ItemStack piece = set.piece(row);
                if (piece != null && !piece.getType().isAir()) {
                    // shown even in a locked slot, so gear stays retrievable if the allowance shrank
                    inv.setItem(c + row * 9, piece.clone());
                } else {
                    inv.setItem(c + row * 9, locked
                            ? item("locked-slot.item", null, Map.of())
                            : item("empty-slot.item", null, Map.of()));
                }
            }
            inv.setItem(c + DYE_ROW * 9, locked && !active
                    ? item("dye.locked.item", "dye.locked.lore",
                            Map.of("number", Integer.toString(setIndex + 1)))
                    : dyeFor(player, set, active, setIndex, data));
        }

        if (page > 0) {
            inv.setItem(previousSlot, item("nav.previous.item", "nav.previous.lore", Map.of()));
        }
        if (page < pagesFor(data) - 1) {
            inv.setItem(nextSlot, item("nav.next.item", "nav.next.lore", Map.of()));
        }
        inv.setItem(closeSlot, item("nav.close.item", "nav.close.lore", Map.of()));
        for (int i = 0; i < buttons.size(); i++) {
            Button button = buttons.get(i);
            inv.setItem(button.index(), fixedItems.computeIfAbsent("button:" + i,
                    k -> ItemSpec.parse(button.spec()).build(Map.of(), button.lore())).clone());
        }
        player.updateInventory();
    }

    /** Show an admin a copy of someone's wardrobe. {@code wearer} is the owner when they are playing on it, else null. */
    public void openView(Player viewer, String ownerName, WardrobeData data, Player wearer) {
        openViewPage(viewer, new WardrobeViewHolder(ownerName, data,
                wearer == null ? ArmorSet.empty() : wornSet(wearer).snapshot()), 0);
    }

    private void openViewPage(Player viewer, WardrobeViewHolder view, int page) {
        WardrobeData data = view.data();
        Inventory inv = plugin.getServer().createInventory(view, SIZE, Text.of(gui.getString("view.title")
                .replace("%player%", view.ownerName()).replace("%page%", Integer.toString(page + 1))
                .replace("%pages%", Integer.toString(pagesFor(data)))));
        view.show(page, inv);
        ItemStack navFiller = item("nav.filler", null, Map.of());
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, navFiller.clone());
        }
        for (int c = 0; c < columns && page * columns + c < data.capacity(); c++) {
            int setIndex = page * columns + c;
            boolean active = data.activeIndex() == setIndex;
            ArmorSet set = active ? view.worn() : data.set(setIndex);
            for (int row = 0; row < ArmorSet.SIZE; row++) {
                ItemStack piece = set.piece(row);
                inv.setItem(c + row * 9, data.isCorrupt(setIndex) ? item("corrupt-slot.item", null, Map.of())
                        : piece != null && !piece.getType().isAir() ? piece.clone()
                        : item("empty-slot.item", null, Map.of()));
            }
            Map<String, String> ph = setPlaceholders(set, setIndex, data);
            inv.setItem(c + DYE_ROW * 9, data.isCorrupt(setIndex) ? item("view.corrupt.item", "view.corrupt.lore", ph)
                    : active ? item("view.worn.item", "view.worn.lore", ph)
                    : set.isEmpty() ? item("view.empty.item", null, ph)
                    : item("view.set.item", "view.set.lore", ph));
        }
        if (page > 0) {
            inv.setItem(previousSlot, item("nav.previous.item", "nav.previous.lore", Map.of()));
        }
        if (page < pagesFor(data) - 1) {
            inv.setItem(nextSlot, item("nav.next.item", "nav.next.lore", Map.of()));
        }
        inv.setItem(closeSlot, item("nav.close.item", "nav.close.lore", Map.of()));
        viewer.openInventory(inv);
    }

    void handleViewClick(Player viewer, WardrobeViewHolder view, int slot) {
        if (slot == closeSlot) {
            viewer.closeInventory();
        } else if (slot == previousSlot && view.page() > 0) {
            openViewPage(viewer, view, view.page() - 1);
        } else if (slot == nextSlot && view.page() < pagesFor(view.data()) - 1) {
            openViewPage(viewer, view, view.page() + 1);
        }
    }

    /** The default or player-given name for a set, used in dyes, lists and messages alike. */
    public String setName(WardrobeData data, int setIndex) {
        String custom = data.name(setIndex);
        // cleaned on display too, for names stored before codes were stripped on entry
        String clean = custom == null ? "" : cleanName(custom);
        return !clean.isEmpty() ? clean
                : gui.getString("default-name").replace("%number%", Integer.toString(setIndex + 1));
    }

    private Map<String, String> setPlaceholders(ArmorSet set, int setIndex, WardrobeData data) {
        Map<String, String> ph = new HashMap<>();
        ph.put("number", Integer.toString(setIndex + 1));
        ph.put("set_name", setName(data, setIndex));
        ph.put("pieces", pieces(set));
        ph.put("first_worn", date(data.firstWorn(setIndex)));
        return ph;
    }

    private ItemStack dyeFor(Player player, ArmorSet set, boolean active, int setIndex, WardrobeData data) {
        Map<String, String> ph = setPlaceholders(set, setIndex, data);
        if (!active && (set == null || set.isEmpty())) {
            return item("dye.store.item", "dye.store.lore", ph);
        }
        String dye = active ? "dye.unequip" : "dye.equip";
        List<String> block = gui.getStringList("requirements");
        List<String> unmet = set == null || block.isEmpty() ? List.of() : requirements.unmet(player, set);
        // the set's placeholders first: a requirement's own text is shown as it is
        return spec(dye + ".item").buildWith(ph, withRequirements(
                ItemSpec.apply(gui.getStringList(dye + ".lore"), ph), ItemSpec.apply(block, ph), unmet));
    }

    private static final String REQUIREMENTS = "%requirements%";
    private static final String REQUIREMENT = "%requirement%";

    /**
     * The lore with {@code block} where it says %requirements%, or below it in a menu file from before that
     * line. The line with %requirement% is repeated for each one; with none unmet nothing is added.
     */
    static List<String> withRequirements(List<String> lore, List<String> block, List<String> unmet) {
        List<String> lines = new ArrayList<>();
        if (!unmet.isEmpty()) {
            for (String line : block) {
                if (line.contains(REQUIREMENT)) {
                    unmet.forEach(requirement -> lines.add(line.replace(REQUIREMENT, requirement)));
                } else {
                    lines.add(line);
                }
            }
        }
        List<String> out = new ArrayList<>();
        boolean placed = false;
        for (String line : lore) {
            if (line.strip().equals(REQUIREMENTS)) {
                if (!placed) {
                    out.addAll(lines);
                }
                placed = true;
            } else {
                out.add(line);
            }
        }
        if (!placed) {
            out.addAll(lines);
        }
        return out;
    }

    public void handleClick(Player player, WardrobeHolder holder, int slot, boolean rightClick) {
        int row = slot / 9;
        int col = slot % 9;
        WardrobeData data = holder.data();

        // buttons and navigation first: they may sit in a column past the grid, not only on the bottom row
        if (handleButtonOrNav(player, holder, slot)) {
            return;
        }
        if (row <= DYE_ROW && (col >= columns || holder.page() * columns + col >= data.capacity())) {
            return;
        }
        if (row <= DYE_ROW && isSavingSlowly(holder.owner(), holder.scope())) {
            playSound(player, "fail");
            message(player, "save-pending");
            return;
        }
        if (row <= DYE_ROW && data.isCorrupt(holder.page() * columns + col)) {
            playSound(player, "fail");
            message(player, "slot-corrupt");
            return;
        }
        if (row < ArmorSet.SIZE) {
            if (col >= columns) {
                return;
            }
            int setIndex = holder.page() * columns + col;
            if (data.activeIndex() == setIndex) {
                return;                          // the active set is locked
            }
            handleArmorSlot(player, holder, setIndex, row);
            return;
        }
        if (row == DYE_ROW) {
            if (col >= columns) {
                return;
            }
            int setIndex = holder.page() * columns + col;
            // a set worn from a slot that has since been locked (a lapsed rank) can still be taken off
            boolean unequipLocked = !rightClick && data.activeIndex() == setIndex;
            if (holder.isLocked(setIndex) && !unequipLocked) {
                playSound(player, "fail");
                message(player, "slot-locked");
                return;
            }
            if (rightClick) {
                rename(player, holder, setIndex);
            } else {
                handleDye(player, holder, setIndex);
            }
        }
    }

    private boolean handleButtonOrNav(Player player, WardrobeHolder holder, int slot) {
        // admin buttons first, so one can sit on the nav row without being swallowed by paging
        for (Button button : buttons) {
            if (button.index() == slot) {
                runEffects(player, button.effects());
                return true;
            }
        }
        WardrobeData data = holder.data();
        if (slot == previousSlot && holder.page() > 0) {
            // a configured left-click replaces the built-in behaviour
            if (!runEffects(player, clickEffects("nav.previous"))) {
                openPage(player, holder, holder.page() - 1);
            }
            return true;
        }
        if (slot == nextSlot && holder.page() < pagesFor(data) - 1) {
            if (!runEffects(player, clickEffects("nav.next"))) {
                openPage(player, holder, holder.page() + 1);
            }
            return true;
        }
        if (slot == closeSlot) {
            if (!runEffects(player, clickEffects("nav.close"))) {
                player.closeInventory();
            }
            return true;
        }
        return false;
    }

    private void handleArmorSlot(Player player, WardrobeHolder holder, int setIndex, int row) {
        ArmorSet set = holder.data().set(setIndex);
        ItemStack cursor = player.getItemOnCursor();
        ItemStack current = set.piece(row);
        boolean cursorEmpty = cursor == null || cursor.getType().isAir();
        boolean currentEmpty = current == null || current.getType().isAir();

        if (cursorEmpty && currentEmpty) {
            return;
        }
        if (!currentEmpty && refusedByRules(player, false)) {
            return;
        }
        final ItemStack newCursor;
        if (cursorEmpty) {
            newCursor = current;
            set.pieces()[row] = null;
        } else {
            // a locked slot can still be emptied, but nothing new goes in
            if (holder.isLocked(setIndex)) {
                playSound(player, "fail");
                message(player, "slot-locked");
                return;
            }
            if (!isArmorForRow(cursor, row)) {
                playSound(player, "fail");
                return;
            }
            // some wearables stack: place one and keep the rest; a stack can't be swapped for a stored piece
            if (cursor.getAmount() > 1) {
                if (!currentEmpty) {
                    playSound(player, "fail");
                    return;
                }
                ItemStack one = cursor.clone();
                one.setAmount(1);
                ItemStack rest = cursor.clone();
                rest.setAmount(cursor.getAmount() - 1);
                set.pieces()[row] = one;
                newCursor = rest;
            } else {
                newCursor = currentEmpty ? null : current.clone();
                set.pieces()[row] = cursor.clone();
            }
        }
        player.setItemOnCursor(newCursor);
        persist(holder, setIndex);
        render(player, holder);
        // next tick, after the cancelled click is answered. Only resend state, never set the cursor again:
        // a click landing before this runs would get back a copy of a piece already put down.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                player.updateInventory();
            }
        });
    }

    /**
     * Shift-click deposit: place one armor piece into the first free matching slot on the current page.
     * Returns true if placed; the caller then removes one from the source stack.
     */
    public boolean tryDeposit(Player player, WardrobeHolder holder, ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        int row = armorRow(item);
        if (row < 0) {
            return false;
        }
        if (isSavingSlowly(holder.owner(), holder.scope())) {
            playSound(player, "fail");
            message(player, "save-pending");
            return false;
        }
        WardrobeData data = holder.data();
        int page = holder.page();
        for (int c = 0; c < columns; c++) {
            int setIndex = page * columns + c;
            if (setIndex >= data.capacity()) {
                break;
            }
            if (data.activeIndex() == setIndex || holder.isLocked(setIndex) || data.isCorrupt(setIndex)) {
                continue;
            }
            ItemStack existing = data.set(setIndex).piece(row);
            if (existing == null || existing.getType().isAir()) {
                ItemStack one = item.clone();
                one.setAmount(1);
                data.set(setIndex).pieces()[row] = one;
                persist(holder, setIndex);
                render(player, holder);
                playSound(player, "store");
                return true;
            }
        }
        return false;
    }

    // from the equippable component, as the game does, so heads, elytra and custom wearables count
    private static int armorRow(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return -1;
        }
        Equippable equippable = item.getData(DataComponentTypes.EQUIPPABLE);
        if (equippable == null) {
            return -1;
        }
        return switch (equippable.slot()) {
            case HEAD -> ArmorSet.HELMET;
            case CHEST -> ArmorSet.CHEST;
            case LEGS -> ArmorSet.LEGS;
            case FEET -> ArmorSet.BOOTS;
            default -> -1;                       // hands, a horse's body, a saddle
        };
    }

    // the active set can be renamed too: a name belongs to the column, not to where its items are
    private void rename(Player player, WardrobeHolder holder, int setIndex) {
        WardrobeData data = holder.data();
        if (data.activeIndex() != setIndex && data.set(setIndex).isEmpty()) {
            playSound(player, "fail");
            message(player, "nothing-to-rename");
            return;
        }
        List<String> title = plugin.messages().lines("input.rename");
        textInput.request(player, title,
                typed -> {
                    if (!player.isOnline() || (typed == null && !canReopen(player))) {
                        return;
                    }
                    // the wardrobe may have changed while the dialog was open: only name the live copy,
                    // and reopen on whatever is live now
                    boolean named = false;
                    String name = typed == null ? "" : cleanName(typed);
                    if (!name.isEmpty() && plugin.sessions().isLive(holder.owner(), data)) {
                        data.setName(setIndex, name);
                        persist(holder, false, setIndex);   // a name moves no items
                        named = true;
                    }
                    int page = holder.page();
                    boolean announce = named;
                    withSession(player, session -> {
                        openPage(player, new WardrobeHolder(player.getUniqueId(), session.scope(), session.data(),
                                0, allowedSlots(player)), Math.min(page, pagesFor(session.data()) - 1));
                        if (announce) {
                            message(player, "renamed");
                            playSound(player, "store");
                        }
                    });
                });
    }

    // after a null answer the player may have died, opened another menu or started a newer prompt
    private boolean canReopen(Player player) {
        if (player.isDead() || textInput.isWaiting(player)) {
            return false;
        }
        InventoryType top = player.getOpenInventory().getTopInventory().getType();
        return top == InventoryType.CRAFTING || top == InventoryType.CREATIVE;
    }

    // legacy (&a, &k, §l) and hex (&#rrggbb)
    private static final java.util.regex.Pattern FORMAT_CODES =
            java.util.regex.Pattern.compile("(?i)[&§](#[0-9a-f]{6}|[0-9a-fk-orx])");

    // codes stripped so a name can't use &k or mimic the menu's state colours
    static String cleanName(String typed) {
        // strip until nothing changes: one pass turns "&&aa" into "&a", which is a code again
        String name = typed;
        String stripped;
        while (!(stripped = FORMAT_CODES.matcher(name).replaceAll("")).equals(name)) {
            name = stripped;
        }
        name = name.trim();
        return name.length() > 32 ? name.substring(0, 32).trim() : name;
    }

    private void handleDye(Player player, WardrobeHolder holder, int setIndex) {
        WardrobeData data = holder.data();
        if (refuseBound(player)) {
            return;
        }
        if (data.activeIndex() == setIndex) {
            if (maySwap(player, holder, -1)) {
                unequip(player, holder);
            }
        } else if (!data.set(setIndex).isEmpty()) {
            if (maySwap(player, holder, setIndex)) {
                equip(player, holder, setIndex);
            }
        } else {
            storeCurrent(player, holder, setIndex);
        }
    }

    // single pieces taken out of a set ignore the cooldown, or building a set by hand would take minutes
    private boolean refusedByRules(Player player, boolean wholeSet) {
        if (player.hasPermission(SwapRules.BYPASS)) {
            return false;
        }
        SwapRules.Check check = swapRules.check(player.getUniqueId(), player.getWorld().getName());
        Map<String, String> left = Map.of("seconds", Long.toString(check.seconds()));
        switch (check.verdict()) {
            case BLOCKED_WORLD -> plugin.messages().send(player, "swap-blocked-world", left);
            case IN_COMBAT -> plugin.messages().send(player, "swap-in-combat", left);
            case COOLDOWN -> {
                if (!wholeSet) {
                    return false;
                }
                plugin.messages().send(player, "swap-cooldown", left);
            }
            default -> {
                return false;
            }
        }
        playSound(player, "fail");
        return true;
    }

    /** Whether the swap rules and other plugins let the player change to {@code target} (-1: only take off). */
    private boolean maySwap(Player player, WardrobeHolder holder, int target) {
        if (refusedByRules(player, true)) {
            return false;
        }
        WardrobeData data = holder.data();
        int from = data.activeIndex();
        if (!new WardrobeEquipEvent(player, from + 1, target + 1).callEvent()) {
            playSound(player, "fail");
            return false;
        }
        // a listener may have done anything: only go on when nothing the swap was checked against has changed
        return player.isOnline() && !player.isDead() && plugin.sessions().isLive(holder.owner(), data)
                && holder.scope().equals(plugin.scopes().scopeFor(player)) && data.activeIndex() == from
                && (target < 0 || !data.set(target).isEmpty()) && !refuseBound(player);
    }

    private void equip(Player player, WardrobeHolder holder, int target) {
        apply(player, holder, WardrobeActions.equip(holder.data(), body(player), target, now()));
    }

    private void storeCurrent(Player player, WardrobeHolder holder, int target) {
        apply(player, holder, WardrobeActions.storeCurrent(holder.data(), body(player), target, now()));
    }

    private void unequip(Player player, WardrobeHolder holder) {
        apply(player, holder, WardrobeActions.unequip(holder.data(), body(player)));
    }

    private void apply(Player player, WardrobeHolder holder, WardrobeActions.Result result) {
        String sound;
        String key;
        switch (result.outcome()) {
            case EQUIPPED -> { sound = "equip"; key = "equipped"; }
            case STORED -> { sound = "store"; key = "stored"; }
            case UNEQUIPPED -> { sound = "unequip"; key = "unequipped"; }
            case INVENTORY_FULL -> { sound = "fail"; key = "inventory-full"; }
            case NO_ARMOR -> { sound = "fail"; key = "no-armor"; }
            case ALREADY_ACTIVE -> { sound = "fail"; key = "already-active"; }
            default -> { return; }
        }
        if (result.outcome().succeeded()) {
            // equip and unequip move gear between player and table, so the player file is saved too
            boolean movedGear = result.outcome() != WardrobeActions.Outcome.STORED;
            if (movedGear) {
                swapRules.swapped(player.getUniqueId());
            }
            persist(holder, movedGear, result.changed());
            render(player, holder);
        }
        playSound(player, sound);
        message(player, key);
    }

    private WardrobeActions.Body body(Player player) {
        return new WardrobeActions.Body() {
            @Override
            public ArmorSet worn() {
                return wornSet(player);
            }

            @Override
            public void wear(ItemStack[] pieces) {
                setWorn(player, pieces);
            }

            @Override
            public boolean stowWorn() {
                return moveToInventory(player, wornSet(player));
            }
        };
    }

    /** Equip a set by index without opening the menu ({@code /wardrobe equip <n>}). */
    public void equipDirect(Player player, int setIndex) {
        withSession(player, session -> {
            WardrobeHolder holder;
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof WardrobeHolder open
                    && open.data() == session.data()) {
                holder = open;
            } else {
                holder = new WardrobeHolder(player.getUniqueId(), session.scope(), session.data(), 0,
                        allowedSlots(player));
            }
            WardrobeData data = holder.data();
            if (setIndex < 0 || setIndex >= data.capacity()) {
                playSound(player, "fail");
                message(player, "no-such-slot");
                return;
            }
            if (data.isCorrupt(setIndex)) {
                playSound(player, "fail");
                message(player, "slot-corrupt");
                return;
            }
            if (holder.isLocked(setIndex)) {
                playSound(player, "fail");
                message(player, "slot-locked");
                return;
            }
            if (data.activeIndex() == setIndex) {
                playSound(player, "fail");
                message(player, "already-wearing");
                return;
            }
            if (data.set(setIndex).isEmpty()) {
                playSound(player, "fail");
                message(player, "setup-empty");
                return;
            }
            if (refuseBound(player)) {
                return;
            }
            if (maySwap(player, holder, setIndex)) {
                equip(player, holder, setIndex);
            }
        });
    }

    /** Print the player's sets for {@code /wardrobe list}. */
    public void sendList(Player player) {
        withSession(player, session -> {
            WardrobeData data = session.data();
            int allowed = allowedSlots(player);
            MessageManager messages = plugin.messages();
            messages.sendPlain(player, "list.header", Map.of());
            for (int i = 0; i < data.capacity(); i++) {
                boolean active = data.activeIndex() == i;
                boolean locked = i >= allowed;
                ArmorSet set = data.set(i);
                if (!active && set.isEmpty() && data.name(i) == null && locked && !data.isCorrupt(i)) {
                    continue;
                }
                String state = active ? messages.get("list.state.wearing")
                        : data.isCorrupt(i) ? messages.get("list.state.damaged")
                        : locked ? messages.get("list.state.locked")
                        : set.isEmpty() ? messages.get("list.state.empty")
                        : messages.format("list.state.pieces", Map.of("pieces", pieces(set)));
                messages.sendPlain(player, "list.line", Map.of(
                        "number", Integer.toString(i + 1), "name", setName(data, i), "state", state));
            }
        });
    }

    // equip and unequip take the worn armor off, which Curse of Binding forbids; store is refused too,
    // since a bound set stored that way could then never be unequipped. Creative ignores the curse, as in vanilla.
    private boolean refuseBound(Player player) {
        if (player.getGameMode() == org.bukkit.GameMode.CREATIVE) {
            return false;
        }
        for (ItemStack piece : wornSet(player).pieces()) {
            if (piece != null && !piece.getType().isAir()
                    && piece.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.BINDING_CURSE) > 0) {
                playSound(player, "fail");
                message(player, "bound-armor");
                return true;
            }
        }
        return false;
    }

    private ArmorSet wornSet(Player player) {
        var inv = player.getInventory();
        return new ArmorSet(new ItemStack[]{inv.getHelmet(), inv.getChestplate(), inv.getLeggings(), inv.getBoots()});
    }

    private void setWorn(Player player, ItemStack[] pieces) {
        var inv = player.getInventory();
        inv.setHelmet(pieces[ArmorSet.HELMET]);
        inv.setChestplate(pieces[ArmorSet.CHEST]);
        inv.setLeggings(pieces[ArmorSet.LEGS]);
        inv.setBoots(pieces[ArmorSet.BOOTS]);
    }

    private boolean moveToInventory(Player player, ArmorSet worn) {
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack piece : worn.pieces()) {
            if (piece != null && !piece.getType().isAir()) {
                items.add(piece);
            }
        }
        long free = Arrays.stream(player.getInventory().getStorageContents())
                .filter(s -> s == null || s.getType().isAir()).count();
        if (free < items.size()) {
            return false;
        }
        player.getInventory().addItem(items.toArray(new ItemStack[0]));
        setWorn(player, new ItemStack[ArmorSet.SIZE]);
        return true;
    }

    private static boolean isArmorForRow(ItemStack item, int row) {
        return armorRow(item) == row;
    }

    // Snapshots on the main thread, then writes all slots in one transaction on the writer thread.
    // savePlayer saves the player file about a second after the commit (coalesced per player), since
    // the table and the player file can't commit atomically together.
    private void persist(WardrobeHolder holder, boolean savePlayer, int... indexes) {
        WardrobeData data = holder.data();
        UUID owner = holder.owner();
        String scope = holder.scope();
        List<WardrobeStorage.SlotWrite> writes = new ArrayList<>(indexes.length);
        for (int index : indexes) {
            writes.add(WardrobeStorage.SlotWrite.of(data, index));
        }
        plugin.storage().save(owner, scope, writes, savePlayer ? WardrobeStorage.Change.GEAR : WardrobeStorage.Change.NAME,
                result -> {
            if (!plugin.isEnabled()) {
                return;                          // drained on disable: nobody left to tell
            }
            plugin.main().execute(() -> {
                if (result == WardrobeStorage.SaveResult.CONFLICT) {
                    // retrying would write over another server's newer copy; storage logged what was refused
                    plugin.sessions().changedElsewhere(owner, data);
                    return;
                }
                boolean saved = result == WardrobeStorage.SaveResult.SAVED;
                if (!saved) {
                    plugin.sessions().writeFailed(owner, scope, data, indexes);
                }
                Player online = plugin.getServer().getPlayer(owner);
                if (online == null) {
                    return;
                }
                if (!saved) {
                    // never silent: until a retry lands, the gear is only in the recovery file
                    message(online, "save-failed");
                }
                if (savePlayer || !saved) {      // the recovery file is only usable with the player's side saved
                    savePlayerSoon(owner);
                }
            });
        });
    }

    private final java.util.Set<UUID> pendingPlayerSaves = new java.util.HashSet<>();
    private static final long PLAYER_SAVE_DELAY_TICKS = 20L;

    /**
     * Save the player file, and their RoyalSkyblock profile when that plugin is installed, about a second
     * from now (coalesced per player). RoyalSkyblock restores inventories from its own rows, so the player
     * file alone doesn't protect a Skyblock server from a crash.
     */
    public void savePlayerSoon(UUID owner) {
        if (!pendingPlayerSaves.add(owner)) {
            return;   // the scheduled save will include this change
        }
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> savePlayerNowOrLater(owner, 0), PLAYER_SAVE_DELAY_TICKS);
    }

    // a few seconds for a piece just taken out to be put down; after that an unrelated item held on the
    // cursor must not keep holding back the save of moves that are already in the table
    private static final int CURSOR_WAITS = 5;

    private void savePlayerNowOrLater(UUID owner, int waited) {
        Player online = plugin.getServer().getPlayer(owner);
        if (online == null) {
            pendingPlayerSaves.remove(owner);
            return;   // gone offline: the server and RoyalSkyblock saved them on quit
        }
        // neither save writes the cursor, so a piece still held there would be left out: wait until it's put down
        if (!cursorEmpty(online) && waited < CURSOR_WAITS) {
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> savePlayerNowOrLater(owner, waited + 1),
                    PLAYER_SAVE_DELAY_TICKS);
            return;
        }
        pendingPlayerSaves.remove(owner);
        savePlayer(online);
    }

    // stores the player's side of their wardrobe changes and notes when it is known to be written
    private void savePlayer(Player player) {
        Runnable written = playerWritten(player);
        if (plugin.skyblockSave().isActive()) {
            player.saveData();                   // without RoyalSkyblock, saveNowAsync writes this same file
        }
        requestSave(player, written);
    }

    // neither save writes the cursor, so with something held there a save confirms nothing
    private Runnable playerWritten(Player player) {
        String scope = plugin.scopes().scopeFor(player);
        return scope == null || !cursorEmpty(player) ? () -> { }
                : plugin.storage().playerSave(player.getUniqueId(), scope);
    }

    private void requestSave(Player player, Runnable written) {
        plugin.skyblockSave().saveNowAsync(player.getUniqueId()).thenAccept(saved -> {
            if (saved) {
                written.run();
            }
        });
    }

    /** Save a player who is leaving the server or their profile, if wardrobe changes of theirs are still on the way. */
    public void saveLeavingPlayer(Player player) {
        String scope = plugin.scopes().scopeFor(player);
        if (scope != null && plugin.storage().needsPlayerSave(player.getUniqueId(), scope)) {
            savePlayer(player);
        }
    }

    /**
     * As {@link #saveLeavingPlayer}, on disable. RoyalSkyblock answers a finished save on the next tick, and
     * there is none any more. A second request within a second of the first is folded into a save still to
     * come, which now is the one RoyalSkyblock makes when it is disabled, after this plugin: that one answers
     * directly.
     */
    void saveOnDisable(Player player) {
        String scope = plugin.scopes().scopeFor(player);
        if (scope == null || !plugin.storage().needsPlayerSave(player.getUniqueId(), scope)) {
            return;
        }
        if (!cursorEmpty(player)) {
            player.closeInventory();             // puts what they hold back into the inventory
        }
        savePlayer(player);
        if (plugin.skyblockSave().isActive()) {
            requestSave(player, playerWritten(player));
        }
    }

    static boolean cursorEmpty(Player player) {
        ItemStack cursor = player.getItemOnCursor();
        return cursor == null || cursor.getType().isAir();
    }

    // a single piece moved between the wardrobe and the player's inventory: the table commits at once,
    // so the player file must follow soon too, or a crash before autosave dupes or loses the piece
    private void persist(WardrobeHolder holder, int index) {
        persist(holder, true, index);
    }

    private ItemStack item(String itemPath, String lorePath, Map<String, String> ph) {
        if (ph.isEmpty()) {
            return fixedItems.computeIfAbsent(itemPath + "|" + lorePath, k -> buildItem(itemPath, lorePath, ph)).clone();
        }
        return buildItem(itemPath, lorePath, ph);
    }

    private ItemStack buildItem(String itemPath, String lorePath, Map<String, String> ph) {
        List<String> lore = lorePath == null ? List.of() : gui.getStringList(lorePath);
        return spec(itemPath).build(ph, lore);
    }

    private ItemSpec spec(String itemPath) {
        return specs.computeIfAbsent(itemPath, path -> ItemSpec.parse(gui.getString(path)));
    }

    /** What a set is made of: the name of the EcoArmor set when it is a whole one, else its pieces' names. */
    public String pieces(ArmorSet set) {
        if (set == null || set.isEmpty()) {
            return gui.getString("no-pieces");
        }
        String wholeSet = ecoArmorSet(set);
        if (wholeSet != null) {
            return gui.getString("whole-set").replace("%set%", prettyName(wholeSet));
        }
        return Arrays.stream(set.pieces())
                .filter(p -> p != null && !p.getType().isAir())
                .map(WardrobeMenu::pieceName)
                .collect(Collectors.joining(", "));
    }

    // the item's own name when it has one, so custom armor doesn't read "Player Head"
    private static String pieceName(ItemStack piece) {
        Component name = piece.getData(DataComponentTypes.CUSTOM_NAME);
        if (name == null && piece.isDataOverridden(DataComponentTypes.ITEM_NAME)) {
            name = piece.getData(DataComponentTypes.ITEM_NAME);
        }
        String plain = name == null ? "" : cleanName(PlainTextComponentSerializer.plainText().serialize(name));
        return plain.isEmpty() ? prettyName(piece.getType().getKey().getKey()) : plain;
    }

    private static final NamespacedKey ECO_ARMOR_SET = new NamespacedKey("ecoarmor", "set");

    // the set's id when all four pieces belong to the same EcoArmor set, else null
    private static String ecoArmorSet(ArmorSet set) {
        String found = null;
        for (ItemStack piece : set.pieces()) {
            String id = piece == null || piece.isEmpty() ? null
                    : piece.getPersistentDataContainer().get(ECO_ARMOR_SET, PersistentDataType.STRING);
            if (id == null || (found != null && !found.equals(id))) {
                return null;
            }
            found = id;
        }
        return found;
    }

    private String date(long millis) {
        if (millis <= 0) {
            return gui.getString("never-worn");
        }
        try {
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern(gui.getString("date-format"), Locale.ENGLISH);
            return fmt.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
        } catch (RuntimeException e) {
            return gui.getString("never-worn");
        }
    }

    private static String prettyName(String key) {
        StringBuilder b = new StringBuilder(key.length());
        boolean up = true;
        for (char ch : key.toCharArray()) {
            if (ch == '_') {
                b.append(' ');
                up = true;
            } else {
                b.append(up ? Character.toUpperCase(ch) : ch);
                up = false;
            }
        }
        return b.toString();
    }

    // row/column (1-indexed) or a raw slot, so configs in the old format keep working
    private int navSlot(String key, int def) {
        int slot = slotFrom("nav." + key, def);
        if (slot < 0 || slot >= SIZE || inGrid(slot, columns)) {
            plugin.getLogger().warning("Menu entry 'nav." + key + "' is at slot " + slot + ", which is outside this"
                    + " menu or on a gear slot; using the default slot instead.");
            return def;
        }
        return slot;
    }

    private int slotFrom(String path, int def) {
        int row = gui.getInt(path + ".row", -1);
        int column = gui.getInt(path + ".column", -1);
        if (row >= 1 && column >= 1 && column <= 9) {
            int index = (row - 1) * 9 + (column - 1);
            if (index >= 0 && index < SIZE) {
                return index;
            }
            plugin.getLogger().warning("Menu entry '" + path + "' is at row " + row + ", column " + column
                    + ", which is outside this menu; using the default slot instead.");
        }
        return gui.getInt(path + ".slot", def);
    }

    private long now() {
        return System.currentTimeMillis();
    }

    private void playSound(Player player, String key) {
        if (!gui.getBoolean("sounds." + key + ".enabled", false)) {
            return;
        }
        String name = gui.getString("sounds." + key + ".name", "");
        if (name == null || name.isBlank()) {
            return;
        }
        playNamedSound(player, name, (float) gui.getDouble("sounds." + key + ".volume", 1.0),
                (float) gui.getDouble("sounds." + key + ".pitch", 1.0));
    }

    void notifySaved(Player player) {
        message(player, "save-recovered");
    }

    public void notifyMoved(Player player, int sets) {
        plugin.messages().send(player, "sets-moved", Map.of("sets", Integer.toString(sets)));
    }

    void notifyChangedElsewhere(Player player) {
        playSound(player, "fail");
        message(player, "changed-elsewhere");
    }

    private void message(Player player, String key) {
        plugin.messages().send(player, key);
    }
}
