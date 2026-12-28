# VH Tool Forge

**Stop sorting through hundreds of jewels by hand.** VH Tool Forge is a client-side companion for Vault Hunters that finds every jewel you own, works out which ones build the tool you want, and then moves exactly those jewels into a backpack for you.

It runs entirely on your side: no server install, no OP, no commands. It works on any server you can already play on.

---

## How it works

### 1. Scan your storage
Open any storage and press **Scan** beside it. VH Tool Forge reads every identified jewel's stats, size and level straight from the item, and remembers which storage it is in.

- **Applied Energistics 2** terminals: the whole network is read, whatever the search box or tabs are showing.
- **Refined Storage** grids: the whole grid is read the same way.
- **Chests, barrels, Sophisticated Storage and backpacks**, and other normal containers.

### 2. Describe the tool you want
Press **,** (comma) to open the planner.

- **Choose a tier and base type:** Chromatic Iron up to Prismatic, as pick, axe, shovel, hammer or sickle. Tool capacity comes from your pack.
- **Enter target values:** Mining Speed, Item Quantity, Item Rarity, Trap Disarm, Copiously, Immortality, Durability, Reach and Hammer Size. Each one is the tool's total, base stats included.
- **Rank your priorities:** set any stat to 1 for most important. Unranked stats share the lowest weight.
- **Tick must-have yes/no stats:** Looter Affinity (when supported by your Vault Hunters version), tool types, Smelting, Pulverizing and Hydrovoid. Soulbound counts as nice-to-have.
- **Add unique jewels** such as Kaleidoscope, Pax, Manabloom, Frozen Heart, Geode (+extra capacity) and Seeker's Eye, with their sizes or capacity bonus.
- **Set limits:** an optional maximum jewel level (on legacy packs; VH 4.0.4 / 3.22.4 uses level-0 lean jewels), extra tool capacity support, and optional Tool Station crafting for missing jewels (stored jewels are always preferred over crafting for equivalent solutions).

### 3. See the result before you build
The planner picks the best set of jewels that fits your tool's capacity and updates as you edit.

- **Must-haves come first.** Every must-have is covered by a stored jewel or a ticked unique. If none is stored, or crafting takes less space, the planner reserves room to craft one at the Tool Station, listing the size and ingredients.
- **Then the number targets,** weighted by your priorities. Exceeding a target earns no extra score, so the planner doesn't waste capacity overshooting.
- **Two previews:** hover **As Entered** and **As Built** to see real Vault Hunters tooltips of the tool you described and the tool these jewels will actually make. As Built uses Vault Hunters' own jewel code.
- **Warnings:** it tells you which targets fall short, what to craft, and whether a high-level jewel would raise the tool's level.

### 4. Collect it
Pick a Sophisticated Backpack on the **Plan** tab, then open each storage and press **Collect**. Identical container jewels may be deposited in batches while AE2/RS extraction requests individual copies. The Plan tab ticks them off as they arrive, grouped by storage. Then take the backpack to the Tool Station (Apply Jewels tab), applying capacity-increasing negative-size unique jewels (like Geode) first.

---

## Works with your pack
Tool tiers, unique jewels and Tool Station recipes are read from your pack's own `config/the_vault` files, so pack changes and custom uniques show up automatically.

## Requirements
- Minecraft **1.18.2** with **Forge**
- **Vault Hunters**, built against Vault Hunters Remastered 4.0.4 (22.0.4) and 3rd Edition 3.22.4
- **Sophisticated Backpacks** for the Collect feature
- Optional: **Applied Energistics 2** and **Refined Storage** for scanning and collecting from their terminals and grids

Install it on your **client only**. Servers don't need it.

## Controls
- **,** (comma): open the planner. You can rebind it in Controls.
- The **Scan** and **Collect** buttons appear beside storage screens. They can be switched off at the top of the planner.

## Good to know
- Collecting works by performing the same clicks you would make yourself (individual extracts in AE2/RS, and batched deposits when identical container jewels share a stack). Some servers have rules about automated inventory actions, so check yours if you're unsure.
- Your scans and settings are saved per world or server in `config/vhtoolforge/data/`.
- Optional client-side update notifications check GitHub's manifest asynchronously and default to critical updates only (`config/vhtoolforge/updates.json`). Change anytime with `/vhtoolforge updates status|on|off|critical|all`. Critical reminders show every 5 eligible launches and normal reminders every 10, with a clickable CurseForge link. No automatic downloads.
- The backpack must be in your main inventory or hotbar while collecting, with at least one empty slot kept free in your main inventory or hotbar for safe extraction/recovery.

## Feedback
Found a bug or have an idea? Leave a comment or open an issue. Screenshots and your pack name help a lot.

[Source](https://github.com/HoYin1600p/VH-Tool-Forge) · [Issues](https://github.com/HoYin1600p/VH-Tool-Forge/issues) · [License (LGPL-3.0-or-later)](https://github.com/HoYin1600p/VH-Tool-Forge/blob/main/LICENSE)
