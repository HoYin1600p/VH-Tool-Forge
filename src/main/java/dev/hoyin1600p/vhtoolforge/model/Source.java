package dev.hoyin1600p.vhtoolforge.model;

import net.minecraft.client.resources.language.I18n;

/** A scanned storage: an AE2 network terminal, an RS grid, or a plain container. */
public final class Source {
    /** What kind of storage was scanned. */
    public enum Kind { AE2, RS, CONTAINER }

    /** Stable id built from the storage kind, dimension and position. */
    public String key;
    /** What kind of storage this is. */
    public Kind kind;
    /** What the player sees, e.g. "ME Terminal" or "Chest". */
    public String label;
    /** Dimension id the storage was scanned in. */
    public String dimension;
    /** Block position, or null for a handheld/wireless terminal. */
    public Integer x, y, z;
    /** When the storage was scanned, in epoch milliseconds. */
    public long scannedAt;
    public boolean enabled = true;
    /** True when schema migration could not reparse one or more jewels from this source. */
    public boolean needsRescan;
    /** True once this source has been freshly scanned under the schema-3 Ender Chest check. */
    public boolean legacyEnderChecked;
    /** True when the player explicitly opted to keep this AE2/RS source enabled despite matching another network. */
    public boolean allowDuplicateNetwork;

    /** The translated name of the storage kind. */
    public String kindName() {
        return switch (kind) {
            case AE2 -> I18n.get("gui.vhtoolforge.source.kind_ae2");
            case RS -> I18n.get("gui.vhtoolforge.source.kind_rs");
            case CONTAINER -> I18n.get("gui.vhtoolforge.source.kind_container");
        };
    }

    /** The block position, or a note that the terminal is wireless, handheld, or an Ender Chest. */
    public String where() {
        if (key != null && key.contains(SourceKeys.ENDER_CHEST_TAG)) {
            return I18n.get("gui.vhtoolforge.source.ender_chest");
        }
        if (x == null) return I18n.get("gui.vhtoolforge.source.wireless");
        return x + ", " + y + ", " + z;
    }
}
