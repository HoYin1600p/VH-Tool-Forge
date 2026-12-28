<p align="center"><img src="src/main/resources/logo.png" width="128" alt="VH Tool Forge logo"></p>

# VH Tool Forge

A client-side companion for **Vault Hunters** (Minecraft 1.18.2, Forge). It finds every jewel you own, works out which ones build the tool you want, and moves exactly those jewels into a backpack for you.

Nothing is installed on the server and no OP or commands are needed, so it works on any server you can already play on.

[CurseForge](https://www.curseforge.com/projects/1727412) · [Issues](https://github.com/HoYin1600p/VH-Tool-Forge/issues)

## Features

- **Scan your storage.** A **Scan** button appears beside storage screens. It reads every identified jewel's stats, size and level, and remembers where each jewel is.
  - Applied Energistics 2 terminals and Refined Storage grids are read in full, whatever the search box shows.
  - Chests, barrels, Sophisticated Storage, backpacks and other normal containers work too.
- **Describe the tool you want.** Press **,** (comma) to open the planner.
  - Pick the tier (Chromatic Iron to Prismatic) and base type (pick, axe, shovel, hammer or sickle).
  - Enter targets for Mining Speed, Item Quantity, Item Rarity, Trap Disarm, Copiously, Immortality, Durability, Reach and Hammer Size. Each one is the tool's total, base stats included.
  - Rank priorities 1 to N; unranked stats share the lowest weight.
  - Tick must-have yes/no stats (`Looter Affinity` when supported by your Vault Hunters version, tool types, Smelting, Pulverizing, Hydrovoid). Soulbound is a nice-to-have.
  - Add unique jewels with their sizes or capacity bonus (such as Kaleidoscope, Pax, Manabloom, Frozen Heart, Geode and Seeker's Eye), set a maximum jewel level (on legacy packs where jewels carry levels; lean jewels on VH 4.0.4 / 3.22.4 have level 0), and add extra tool capacity if your pack grants it.
  - Optionally allow crafting missing jewels (Soulbound or fixed-value stats) at the Tool Station when storage falls short (stored jewels are always preferred over crafting for equivalent solutions).
- **See the result first.** Must-haves are covered before anything else, from storage or by reserving room to craft one. The rest of the capacity goes to your targets by priority using a bounded greedy-and-local-search heuristic (from multiple starting orders); exceeding a target earns no extra score, so capacity isn't wasted overshooting.
  - **As Entered** and **As Built** previews show real Vault Hunters tooltips. As Built uses Vault Hunters' own jewel application code.
- **Collect it.** Choose a Sophisticated Backpack, open each storage and press **Collect**. Identical container jewels may be deposited in batches while AE2/RS extraction requests individual copies, and collected jewels are ticked off on the Plan tab (handling stacked lean jewels; scanning counts at most 64 copies per identical stack or grid entry).
- **Follows your pack.** Tool tiers, unique jewels and Tool Station recipes are read from the pack's own `config/the_vault` files (supporting both VH 4.0.4+ / 3.22.x `gear_catalogue/` and legacy layouts).

## Requirements

| | |
|---|---|
| Minecraft | 1.18.2 |
| Loader | Forge 40.x |
| Required | Vault Hunters (built against Remastered 4.0.4 / 22.0.4 and 3rd Edition 3.22.4) |
| Needed for Collect | Sophisticated Backpacks |
| Optional | Applied Energistics 2, Refined Storage, JEI (keeps its item list clear of the buttons) |

Install on the **client only**.

## Usage notes

- **,** (comma) opens the planner. You can rebind it under Controls → VH Tool Forge.
- The Scan and Collect buttons can be switched off at the top of the planner.
- The target backpack must be in your main inventory or hotbar while collecting, with at least one empty slot kept free in your main inventory or hotbar for safe extraction/recovery.
- Collecting performs the same clicks you would make (individual extracts in AE2/RS, and batched deposits when identical container jewels share a stack). Check your server's rules on automated inventory actions if you are unsure.
- Scans and settings are saved per world or server in `config/vhtoolforge/data/`.
- **Update notifications (client-only).** On launch, VH Tool Forge asynchronously checks `update.json` on GitHub (bounded size, timeouts, fail-closed) and shows available updates on the main menu (coordinated with other HoYin1600p mods) and in chat with a fixed clickable CurseForge link. By default, only `[CRITICAL]` updates are shown; normal updates require opting in. Critical reminders appear every 5 eligible client launches and normal reminders every 10 (at most one increment and chat message per launch, only after reaching a playable world). Settings are stored in `config/vhtoolforge/updates.json` (`checkForUpdates`: `true`, `updateTypes`: `"CRITICAL"` or `"ALL"`). No auto-downloads or server changes happen.
  - `/vhtoolforge updates` / `/vhtoolforge updates status`: show enabled state and active filter.
  - `/vhtoolforge updates on` / `off`: enable or disable checks immediately.
  - `/vhtoolforge updates critical` / `all`: show critical updates only (default) or all updates immediately.
- The solver uses a bounded heuristic rather than exhaustive exponential search, caps numeric target scores at 100% (overshooting earns no extra score), prefers stored jewels over crafting for equivalent solutions, and scanning caps identical stacked entries at 64 copies per slot or grid entry.
- On VH 4.0.4 / 3.22.4, Vault Hunters uses level-0 lean jewels, so the maximum jewel level filter only appears on legacy packs.

## Building

Requires JDK 17. Run:

```
./gradlew build
```

The mod jar is written to `build/libs/`. Nothing needs to be downloaded by hand: the mods it compiles against (Vault Hunters, Applied Energistics 2, Refined Storage, JEI) are fetched from CurseForge through [CurseMaven](https://cursemaven.com), using the file ids in `gradle.properties`.

`./gradlew build` also runs the checks:

- the unit tests (`CollectorTest`, `StoreTest`, `PackConfigTest`, `PlannerTest`, `SolverTest`, `StatIdsTest`, `ScannerTest`, `FormatTest`, `HitAreaTest`, `TargetsTabTest`, `StorageButtonLayoutTest`, and the `client.update` notifier tests);
- `compileAgainstVaultHunters3`, which compiles the mod a second time against the newest regular (non-Remastered) Vault Hunters 3rd Edition file. The main build uses the Remastered line.

To build against a jar that is not on CurseForge, such as a newer pack build, pass its path. This replaces only that dependency: `-Pvault_jar=path/to/the_vault-….jar` (and `-Pvault3_jar` for the Vault Hunters 3rd Edition check). The same works with `-Pae2_jar`, `-Prs_jar` and `-Pjei_jar`.

## License

[LGPL-3.0-or-later](LICENSE). Vault Hunters and the other mods named here belong to their respective authors; this project is not affiliated with them.
