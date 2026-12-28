# Changelog

All notable changes to VH Tool Forge are documented in this file.

## 1.1.1

### Planner GUI
- Removed the five legacy individual looting affinity toggles (`Wooden Affinity`, `Ornate Affinity`, `Gilded Affinity`, `Living Affinity`, and `Coin Affinity`) from the planner GUI, since chest looting is covered by `Looter Affinity` and coins no longer require an affinity.
- Automatically migrate any previously saved individual chest-affinity selections to `Looter Affinity` (and drop saved `Coin Affinity`) when loading existing world data, while continuing to recognize legacy and unique jewels in storage. Note that selecting even one legacy chest affinity now maps to full `Looter Affinity` coverage, and view-only opens do not rewrite the file on disk; once saved after an edit, the file stays compatible with `1.1.0` (schema v3) but does not restore the old individual toggles.
- On older Vault Hunters builds without `Looter Affinity`, chest affinities can no longer be set as must-haves (any migrated `looter_affinity` selection stays hidden and inactive there, and will activate if you later upgrade to a Vault Hunters build that supports `Looter Affinity`).

## 1.1.0

### Update Notifications
- Added the client-only update notifier (`config/vhtoolforge/updates.json`, raw GitHub `update.json` manifest, coordinated main-menu row, fixed clickable CurseForge link, critical-only default filter, 5-launch critical / 10-launch normal chat reminder cadence, and `/vhtoolforge updates [status|on|off|critical|all]` client commands).

### Vault Hunters 4.0.4 Remastered & 3.22.4 Compatibility
- Added support for Vault Hunters 4.0.4 (22.0.4) Remastered and 3rd Edition 3.22.4 lean jewels (including stacked lean jewel scanning, batched container deposits, and level-0 normalization via reflection with safe fallback on older jars).
- Added support for `gear_catalogue/` pack layouts (`gear_slots.json`, `affixes.json`, `passthrough` sections, and `unique_effects.json`) while retaining fallback support for legacy `gear_modifiers/` configs.
- Added safe dynamic registry lookup for `Looter Affinity` (no longer crashes on older Vault Hunters builds lacking that field).
- Added support for capacity-adding unique jewels (negative jewel sizes such as Geode), optional Tool Station crafting for fixed-value stat jewels and Soulbound, and updated Tool Station (`Apply Jewels` tab) terminology.
- Added double-chest canonicalization, per-player Ender Chest keys (with localized MC 1.18.2 name recognition), Sophisticated Core `realInventorySlots` and native click routing, and AE2/RS wireless binding keys.

### Reliability & Safety Hardening
- Hardened the Collector state machine with phase timeouts, exact NBT verification during splits and deposits, swap-on-full detection and verified restoration, late bounce-back rollback, latency-scaled confirmation ticks, uncertain-deposit tracking across disconnects/closes, same-backpack guards, and mandatory empty main-inventory slot checks.
- Blocked manual clicks, releases, drags, scrolls, and item-moving hotkeys on the active storage screen while collecting.
- Hardened store persistence with schema versioning (`v1`/`v2`/`v3` migrations with `.v1.bak`/`.v2.bak` backups), corrupt-file protection, atomic writes with retry backoff, multiplayer plan ownership isolation, and sibling-world collision safety (including case-insensitive, numbered-suffix, and `level.dat` checks).
- Improved solver correctness with bidirectional `Looter Affinity` / chest-affinity equivalence, bounded exact fallback and craft-minimizing passes for required flags, marginal headroom tie-breaking, and deduplication for large stacked inventories.
- Improved planner GUI responsiveness and layout at narrow/short resolutions (`320×240`), scroll hit-area clipping, async stale-result rejection, preview error reporting, debounced saves, compact `22×20` storage buttons fallback, and complete `en_us.json` localization parity.

## 1.0.0

- Initial release for Minecraft 1.18.2 (Forge 40.x) and Vault Hunters.
- Client-side storage scanning for Applied Energistics 2 terminals, Refined Storage grids, and standard containers.
- Planner screen with tool tier/base type selection, prioritized numeric targets, must-have/nice-to-have flags, unique jewels, live Vault Hunters tooltips (`As Entered` / `As Built`), and source management.
- Guided Jewel collection into a chosen Sophisticated Backpack with locked plan tracking and JEI button-area exclusion.
