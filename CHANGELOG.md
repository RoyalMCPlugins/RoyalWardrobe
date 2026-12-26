## 2026.52.2 - 2026-12-25

A small safety release. We recommend updating soon if you use RoyalSkyblock.

### Before you update
- Back up `plugins/RoyalWardrobe/` and your database, as before any update. This version adds no settings and changes no database tables, so you can go back to 2026.52.1.
- **Only if you use RoyalSkyblock and changed or blanked `wardrobe.scope-placeholder`, or don't have PlaceholderAPI:** wardrobes now follow the profile. Sets stored in a shared wardrobe before stay saved, but are not moved to a profile. Ask players to take them out before you update.

### Changes
- With RoyalSkyblock, each profile always has its own wardrobe, whatever `wardrobe.scope-placeholder` says. If the setting holds something else, the console says once that it is not used.
- PlaceholderAPI is no longer needed for wardrobes per profile.
- Without RoyalSkyblock nothing changes: one wardrobe per player, or per profile of another profile plugin through its placeholder.

## 2026.52.1 - 2026-12-25

### Before you update
- Back up `plugins/RoyalWardrobe/` and your database first.
- New settings are now added to your `config.yml` at startup, with their comments. Your own lines are not changed, and the old file is kept as `config.yml.bak-<date>`.
- `slots.max` is not added when it is missing. Without it, the limit is the number of sets the menu holds, as before.
- `gui/wardrobe.yml` is not changed. The new lines for requirements show below the text of a set. Put `%requirements%` in `dye.equip.lore` and `dye.unequip.lore` to move them.

### Features
- The menu shows under a set which requirements of its armor the player doesn't meet, such as a skill level. This works with EcoArmor and EcoItems and is on by default. Neither plugin is needed.
- The text comes from the armor's own `not-met-lines`. A requirement without any is not shown.
- `requirements` in `gui/wardrobe.yml` sets the wording. Add `requirements: []` to show nothing.

### Fixes
- A MySQL config without a `properties` line can log in to a new MySQL 8 server.

## 2026.52.0 - 2026-12-24

### Before you update
- **Back up first.** Copy `plugins/RoyalWardrobe/` and your database. Sets changed on this version are stored in a new format. An older version shows those as damaged (locked, not lost), so going back needs that copy.
- The plugin does not start when `config.yml`, `messages.yml` or `gui/wardrobe.yml` has a YAML error. The console names the file and line.

### Features
- Swap rules: a cooldown, no swapping in combat, and blocked worlds. All off by default. Copy the `swapping` section from the default `config.yml` in the jar to use them.
- Staff commands: `/wardrobe view`, `/wardrobe failed` and `/wardrobe clear-damaged`.
- Sets follow the coop rules of RoyalSkyblock 2026.52.1 when a member leaves.
- Placeholders for the active set and the slots in use, and an event other plugins can cancel.
- Menus show the real armor names.

### Fixes
- Changes made while the database is down are kept and stored later, also across a restart.
- Gear moves are saved with the RoyalSkyblock profile.
- A worn set can always leave a slot that got locked.
- Bound armor and items another plugin protects are left alone.
- Per-profile wardrobes stay closed instead of opening the shared one when RoyalSkyblock or PlaceholderAPI fails to load.

## 2026.50.0 - 2026-12-10

### Features
- let several servers share one MySQL wardrobe database (`d2f2835`)

### Fixes
- save the player file soon after a single wardrobe piece moves (#19) (`83b6344`)
- change nothing on reload when a config file has a YAML error (#18) (`8382c6b`)
- parse wardrobe menu items once per reload instead of on every click (`f20246a`)
- build head:<name> menu items from a name-only profile (`63fafa3`)
- never leave a player claimed after they left or a release failed (`d20bbab`)

### Documentation
- say each server needs its own database for now (`e599794`)

## 2026.41.1 - 2026-10-11

### Fixes
- cancel a queued dialog answer when the prompt is dismissed (`de10c97`)

## 2026.41.0 - 2026-10-10

### Fixes
- retry failed wardrobe writes and lock the wardrobe until they save (`11f0882`)

### Refactors
- read all player-facing text from config (`5810000`)
- replace the sign input with a native text dialog (`1024372`)

### Documentation
- add AGENTS.md with the suite's development standards (`da499e3`)

### Other
- Close open menus and restore prompt signs on disable (`e8ab7dc`)

## 2026.40.0 — 2026-10-03

### 🐛 Fixes
- apply busy_timeout as well as journal_mode (`01812c4`)
- run player_command buttons on the next tick (`917a7cc`)

## 2026.39.2 — 2026-09-24

### 🐛 Fixes
- keep per-profile wardrobes when the profile expansion drops out (`da3b910`)
- use the ISO week-year for release versions (`ec409bb`)

### ⚡ Performance
- coalesce the player-file save after wardrobe equips (`bacb52e`)

## 2026.39.1 — 2026-09-24

### 🐛 Fixes
- strip set-name codes until none are left (`8e816f5`)
- reload the scope placeholder with /wardrobe reload (`ca9f2b2`)
- settle wardrobe clicks at the highest listener priority (`389859e`)
- store wardrobe set names as plain text (`402fba2`)
- log wardrobe menu config warnings once per reload (`9fc87fe`)
- report the wardrobe scope mode to bStats (`1a3852a`)
- keep the rename sign off block entities and blocks already in use (`56112f8`)
- accept wardrobe pieces by equippable slot, one at a time (`4aff790`)
- commit each wardrobe swap in one transaction (`a0ac482`)
- refuse per-profile wardrobes when no profile resolves (`41a5868`)
- close wardrobes on reload and keep sets past a shrunk menu visible (`5adba0f`)
- keep one live wardrobe per player so menus can't go stale (`29a3159`)
- refuse to open a wardrobe that failed to load (`9e2dfc7`)
- stop re-setting the cursor a tick after a wardrobe click (`2eaf32e`)

### ♻️ Refactors
- look wardrobe sounds up in the sound registry (`d59cc8e`)

### 📝 Documentation
- cover damaged slots, set names, profile scoping and commands (`0631231`)
- add MIT license (`92c4f8e`)

## 2026.39.0 — 2026-09-23

### 🔧 Other
- paper-api 26.2.build.121-stable -> 26.2.build.123-stable (`c4cf494`)

## 2026.37.0 — 2026-09-13

### 🐛 Fixes
- release at 10:00 Central or later, not exactly 10:00 (`d367ba6`)

## 2026.36.0 — 2026-09-06

### ✨ Features
- set names and GUI-free equipping (`3949c63`)

### 🐛 Fixes
- serialize wardrobe loads behind queued saves (`ab71d87`)

### 📝 Documentation
- state the Paper 26.2-or-newer requirement (`8c3acb3`)

## 2026.32.0 — 2026-08-07

### ✨ Features
- report anonymous usage stats via bStats (`0e924f7`)
- place wardrobe nav by row/column and split out messages.yml (`885d6d6`)
- permission-based wardrobe slot limits (`c807c1a`)

### 🐛 Fixes
- make wardrobe writes ordered, snapshotted, drained and loud (`ec6e5fa`)

### 📝 Documentation
- add a README and clear out NoHunger leftovers (`6688354`)

## 2026.29.0 — 2026-07-18

### ✨ Features
- authentic Hypixel column wardrobe (dyes, active-lock, paging, dates) (`59d707a`)
- RoyalWardrobe — Hypixel-style armor wardrobe (`19c8baf`)

### 🐛 Fixes
- allow own-inventory use so pieces can be placed; add shift-deposit (`41e4dd7`)

### ♻️ Refactors
- move to the suite's EcoMenus dialect + MySQL default (`a110519`)

