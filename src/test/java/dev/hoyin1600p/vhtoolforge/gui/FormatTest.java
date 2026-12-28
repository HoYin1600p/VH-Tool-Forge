package dev.hoyin1600p.vhtoolforge.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Covers pure-Java helpers in {@link Format} that run without Minecraft client state. */
class FormatTest {
    @Test
    void titleMapsBaseTypeIdsToStatNames() {
        assertEquals("Picking", Format.title("PICKING"));
        assertEquals("Mining Speed", Format.title("MINING_SPEED"));
        assertEquals("Pick", Format.title("PICK"));
    }

    @Test
    void trimRemovesTrailingZerosAndDecimals() {
        assertEquals("0", Format.trim(0.0));
        assertEquals("10", Format.trim(10.0));
        assertEquals("3.5", Format.trim(3.50));
        assertEquals("2.25", Format.trim(2.254));
        assertEquals("-1.5", Format.trim(-1.5));
    }

    @Test
    void exactDecimalPreservesSmallPrecisionWithinMaxLen() {
        assertEquals("0", Format.exactDecimal(0.0, 8));
        assertEquals("4096", Format.exactDecimal(4096.0, 8));
        assertEquals("0.004", Format.exactDecimal(0.004, 8));
        assertEquals(".0000001", Format.exactDecimal(0.0000001, 8));
        assertEquals("1.234568", Format.exactDecimal(1.2345678, 8));
        assertEquals("12345.67", Format.exactDecimal(12345.674, 8));
    }

    @Test
    void parseIntAndParseDoubleHandleEmptyAndInvalidInputs() {
        assertNull(Format.parseInt(null));
        assertNull(Format.parseInt(""));
        assertNull(Format.parseInt("   "));
        assertNull(Format.parseInt("abc"));
        assertEquals(42, Format.parseInt("42"));
        assertEquals(-5, Format.parseInt("-5.9"));

        assertNull(Format.parseDouble(null));
        assertNull(Format.parseDouble(""));
        assertNull(Format.parseDouble("."));
        assertNull(Format.parseDouble("xyz"));
        assertEquals(0.25, Format.parseDouble("0.25"), 1e-12);
        assertEquals(12.0, Format.parseDouble("12"), 1e-12);
    }

    @Test
    void shortDimStripsNamespace() {
        assertEquals("", Format.shortDim(null));
        assertEquals("overworld", Format.shortDim("minecraft:overworld"));
        assertEquals("vault_123", Format.shortDim("the_vault:vault_123"));
        assertEquals("custom", Format.shortDim("custom"));
    }
}
