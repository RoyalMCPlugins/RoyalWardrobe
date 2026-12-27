# RoyalWardrobe

A Hypixel-style armour wardrobe. Players store complete gear sets and swap between them from a menu,
instead of juggling armour in their inventory.

Part of the Royal plugin suite. Works standalone; scopes wardrobes per profile when RoyalSkyblock is
installed. Requires Paper 26.2 or newer.

---

## How it works

The menu is a grid of **columns**, one per saved set, read top to bottom: helmet, chestplate,
leggings, boots. Below each column is a dye that acts as its button.

| Dye | State | Click |
|---|---|---|
| Gray | Empty slot | Stores the armour you're currently wearing |
| Pink | Holds a set | Equips it, putting whatever you were wearing back into the slot |
| Lime | The set you're wearing | Unequips it back into its slot |
| Red pane | Slot beyond your permission limit | Nothing — but gear already inside stays visible and retrievable |
| Structure void | A stored set that couldn't be read back | Nothing — it is left untouched for an admin to recover (the console logs which) |

Right-click a set's dye to name it. Names are plain text; colour codes are stripped.

The set you are wearing is locked in place: it can't be edited while active, so a swap can't lose
half an outfit. Gear is always **moved**, never copied — the active set lives on the player, and its
saved row is empty until it comes off.

You can also build sets by hand: drag individual pieces into any inactive column, or shift-click a
piece from your inventory to drop it into the first empty matching slot. A piece goes in the row it is
worn in, so anything the game lets you wear there counts, custom wearables included.

With EcoArmor or EcoItems, a set whose armor has requirements the player doesn't meet (a skill level, say)
lists them under its name. The text is the armor's own `not-met-lines`, so a requirement without any is not
listed. `requirements` in `gui/wardrobe.yml` sets the wording. Neither plugin is needed.

If the wardrobe can't be read (the database is down, say), it stays shut rather than opening empty:
storing into a slot that only looks free would overwrite the set that is really there.

### When the database goes away

A change the database would not take is retried, and the wardrobe stays locked until it is through.
Meanwhile it is kept in `plugins/RoyalWardrobe/unsaved-wardrobes.yml`, so stopping the server doesn't lose
it: the next start stores it, provided the player's own inventory was saved along with it. Gear that can't
be put back safely (the inventory save isn't confirmed, or the wardrobe changed since) is held in that file
for an admin: `/wardrobe failed` lists it. Check whether the player still has the gear before giving it back.
The file disappears once there is nothing left in it.

The plugin does not start when `config.yml`, `messages.yml`, `gui/wardrobe.yml` or that file has a YAML
error; the console names the file and line.

New settings are added to `config.yml` at startup after an update, with their comments. Your own lines are not changed,
and the file from before is kept next to it as `config.yml.bak-<date>`. Only
`slots.max` is left for you to add: without it the limit is what the menu holds.

### RoyalSkyblock profiles

There is nothing to set up. RoyalWardrobe asks RoyalSkyblock for the active profile; PlaceholderAPI isn't
needed. While a profile is loading, or when RoyalSkyblock is off, older than 2026.52.2 or missing on a server that
used it, wardrobes stay closed.

**Adding RoyalSkyblock to a running server.** At their next join, the sets each player had saved go to the oldest
profile they own that isn't Ironman, once. The database is copied first (`wardrobe.db.before-profiles`, or tables
ending in `_before_profiles`). Players who own no such profile keep the sets stored until they do. On MySQL this
starts five minutes after the first start with this version, so start servers without RoyalSkyblock first if they
share the database. If such a server used it in the last 30 days, or there are sets on profiles already, nothing
moves by itself: `/wardrobe old-data` lists the players and `/wardrobe old-data move <player>` moves one.

**Co-ops.** When a member leaves a co-op, the sets saved on that profile follow the rest of their things: into the
wardrobe of the profile they are paid out to, or, with forfeit rules, to whoever claims them. Unclaimed ones
are deleted when the claim runs out, as are the owner's when a profile is deleted. Moved sets take the next
free slots, past the player's limit if need be; gear in locked slots can always be taken out.

**Removing RoyalSkyblock for good.** Take it off every server that shares the database first. Islands and the inventories of other profiles can't be reached without it.
Wardrobes then stay closed (also after updating a server that removed it earlier but still has its folder and sets
on profiles) until you run `/wardrobe skyblock-removed confirm` and restart: from then on every player has one wardrobe. This counts for
all Royal plugins on the server. Sets saved on profiles stay stored, and
`/wardrobe hand-back <player> <profile>` puts one profile's sets into the player's wardrobe.

---

## Commands

```text
/wardrobe            Open your wardrobe        (aliases: /wr, /gear)
/wardrobe equip <n>  Swap to set n without opening the menu (keybind- and macro-friendly)
/wardrobe list       List your sets
/wardrobe reload     Reload config, messages, menu and scope; closes open wardrobes first.
                     Storage settings apply on restart.

/wardrobe view <player> [profile]                   Look into a wardrobe, read-only
/wardrobe failed [give|discard <id>]                Gear that could not be saved: list it, take it or drop it
/wardrobe clear-damaged <player> <slot> [profile]   Empty an unreadable slot, keeping its data in a file
/wardrobe old-data [move <player>]                  Sets without a profile: list them, or move a player's
/wardrobe skyblock-removed [confirm]                RoyalSkyblock was removed for good
/wardrobe hand-back <player> <profile>              After that: give a profile's sets to their player
```

## Permissions

```text
royalwardrobe.use     default: true    Open and use the wardrobe
royalwardrobe.admin   default: op      /wardrobe reload and the commands about other players
royalwardrobe.bypass  default: false   Ignore the cooldown, combat and world rules
```

### Slot limits

Players get `slots.default` slots (1 out of the box). Grant more with numbered permissions — the
highest one a player holds wins:

```text
royalwardrobe.slots.3     three slots
royalwardrobe.slots.10    ten slots
royalwardrobe.slots.*     the configured maximum
```

The node prefix is `slots.permission`, so it can be renamed. `slots.max` caps everything, and no rank
can exceed the menu's own capacity.

---

## Configuration

### `config.yml`

```yaml
storage:
  type: SQLITE            # or MYSQL
  sqlite-file: wardrobe.db
  server-id: ""           # this server's name when sharing a MySQL database; empty generates one
  mysql:
    host: localhost
    port: 3306
    database: royalwardrobe
    username: root
    password: ""
    properties: useSSL=false&characterEncoding=utf8&allowPublicKeyRetrieval=true
    pool-size: 10

slots:
  default: 1                            # slots with no rank
  permission: royalwardrobe.slots       # prefix for the numbered nodes above
  max: 18                               # hard ceiling

swapping:                               # when a set may be put on or taken off; all off by default
  cooldown-seconds: 0
  combat-seconds: 0                     # after hitting or being hit by another player
  combat-with-mobs: false
  blocked-worlds: []

wardrobe:
  # Not used with RoyalSkyblock. Without it, another profile plugin's placeholder can go here.
  scope-placeholder: "%royalskyblock_profile_id%"
```

With RoyalSkyblock (2026.52.2 or newer), each profile has its own wardrobe, see
[RoyalSkyblock profiles](#royalskyblock-profiles); `scope-placeholder` is not used there. Without it each
player has one wardrobe. For another profile plugin, set `scope-placeholder` to its placeholder (needs
PlaceholderAPI): then a player it gives no profile for can't open a wardrobe, and once it has been seen, a start
where that plugin is missing keeps wardrobes closed. Blank the setting to go back to one per player.

Switching storage backend does **not** migrate existing wardrobes.

### Placeholders

With PlaceholderAPI: `%royalwardrobe_active_name%`, `%royalwardrobe_active_slot%` (0 when no set is worn),
`%royalwardrobe_used%` and `%royalwardrobe_slots%`. They answer from memory; a wardrobe that isn't loaded yet
is loaded in the background.

### For other plugins

`com.mystipixel.royalwardrobe.api.WardrobeEquipEvent` fires before a set is put on, changed or taken off, and
can be cancelled.

### `messages.yml`

All player-facing chat, including `/wardrobe` command output and the `/wardrobe list` lines. Every key
is optional — delete a line to use the wording shipped in the plugin jar, or set it to `""` to silence
that message. Keep `save-failed` audible: it means what's on screen isn't what's
stored, and continuing to move gear can lose it.

### `gui/wardrobe.yml`

Item, name and lore for each menu element, the sounds block, and the bottom navigation. A key missing
from your copy uses the one shipped in the plugin jar; set a `lore:` to `[]` to show no lore.

Navigation buttons are placed by `row`/`column` (both 1-indexed), and a raw `slot:` index still works.
Each may carry a `left-click:` list that **replaces** its built-in behaviour, and the `buttons:` list
adds your own:

```yaml
buttons:
  - item: 'ender_pearl name:"&bSpawn"'
    row: 6
    column: 3
    left-click:
      - id: player_command
        args: {command: "spawn"}
      - id: close
```

Available click ids: `close` (or `close_inventory`), `message`, `player_command`, `console_command`,
`play_sound`.

The gear grid itself is computed from `columns-per-page` and `pages` rather than authored slot by
slot, because a column *is* one outfit read helmet to boots — those positions carry meaning.

---

## Storage

One row per wardrobe slot. Writes go through a single writer thread so two rapid clicks on the same
slot can't land out of order, and a failed write tells the player rather than failing silently. On
shutdown the queue is drained before the pool closes.

### Several servers, one wardrobe

Point every server at the same MySQL/MariaDB database and a player's wardrobe follows them from server
to server.

- **The servers must share player inventories too.** The set a player is wearing lives on the player,
  not in the wardrobe table. Without an inventory sync, a player who wears a set on one server arrives
  on the next with that slot marked worn and no armor on them.
- **A wardrobe opens only after the last server saved it.** The server a player left marks their
  wardrobe saved once its last write commits. The next server waits up to five seconds for that before
  opening it; if it is still not saved, the player sees `load-busy` and can try again. A server that
  crashed stops counting after a minute, and its players' wardrobes open elsewhere.
- **No server writes over another's newer copy.** Every wardrobe has a version that each save raises.
  A save only lands if the version is still the one this server loaded, so a stale copy can't undo a
  change made elsewhere. The refused change is logged in full (severe level) and the player sees
  `changed-elsewhere`; opening the wardrobe again shows the current sets.
- **Servers starting together upgrade the database once.** The schema has a version, and the first
  server to start migrates it while the others wait.
- **Give each server its own `server-id`**, or leave it empty and each server keeps a generated one in
  `server-id.txt`. Copying that file to another server makes them look like one server.

## Metrics

Reports anonymous usage to [bStats](https://bstats.org/plugin/bukkit/RoyalWardrobe/32731). Turn it
off for the whole server in `plugins/bStats/config.yml`.
