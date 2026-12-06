package com.smartresident.ui.screens;

import com.smartresident.admin.AuditEntry;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AuditFormatTest {

    @Test
    void prettyIndentsAndKeepsOrderAndNumbers() {
        String out = AuditFormat.pretty("{\"tx\":\"TX-1\",\"amount\":500000,\"ok\":true,\"x\":null,\"list\":[1,\"a\"],\"o\":{}}");
        assertEquals("{\n  \"tx\": \"TX-1\",\n  \"amount\": 500000,\n  \"ok\": true,\n  \"x\": null,\n  \"list\": [\n    1,\n    \"a\"\n  ],\n  \"o\": {}\n}", out);
    }

    @Test
    void prettyKeepsUnicodeAndEscapes() {
        String out = AuditFormat.pretty("{\"reason\":\"Phòng \\\"sinh hoạt\\\"\\nbảo trì\"}");
        assertTrue(out.contains("Phòng \\\"sinh hoạt\\\"\\nbảo trì"), out);
    }

    @Test
    void prettyFallsBackOnInvalidJson() {
        assertEquals("{oops", AuditFormat.pretty("{oops"));
        assertEquals("—", AuditFormat.pretty(null));
        assertEquals("—", AuditFormat.pretty("  "));
    }

    @Test
    void summaryIsOneLine() {
        assertEquals("from: ACTIVE • to: LOCKED", AuditFormat.summary("{\"from\":\"ACTIVE\",\"to\":\"LOCKED\"}", 80));
        assertEquals("a: 1…", AuditFormat.summary("{\"a\":1,\"b\":2}", 5));
        assertEquals("", AuditFormat.summary(null, 10));
    }

    @Test
    void parseInput() {
        assertNull(AuditFormat.parseInput("  ", false));
        assertEquals(LocalDateTime.of(2026, 12, 6, 8, 30), AuditFormat.parseInput("2026-12-06 08:30", false));
        assertEquals(LocalDateTime.of(2026, 12, 6, 0, 0), AuditFormat.parseInput("2026-12-06", false));
        // chỉ có ngày ở cận trên -> hết ngày đó (00:00 hôm sau, cận trên loại trừ)
        assertEquals(LocalDateTime.of(2026, 12, 7, 0, 0), AuditFormat.parseInput("2026-12-06", true));
        assertThrows(IllegalArgumentException.class, () -> AuditFormat.parseInput("06/12/2026", false));
        assertThrows(IllegalArgumentException.class, () -> AuditFormat.parseInput("2026-13-40 99:99", false));
    }

    @Test
    void csvEscapesAndNeutralizesFormulas() {
        assertEquals("a", AuditFormat.csv("a"));
        assertEquals("\"a,b\"", AuditFormat.csv("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", AuditFormat.csv("say \"hi\""));
        assertEquals("'=1+1", AuditFormat.csv("=1+1"));
        assertEquals("", AuditFormat.csv(null));
        AuditEntry e = new AuditEntry(1, LocalDateTime.of(2026, 12, 6, 9, 12, 5), null, "admin", "CARD_BLOCK", "CARD", "SRC-1",
                "SUCCESS", "c-1", "QL-01", "{\"a\":1}");
        String csv = AuditFormat.toCsv(List.of(e));
        assertTrue(csv.startsWith("event_time,actor,"));
        assertTrue(csv.contains("06/12/2026 09:12:05,admin,CARD_BLOCK,CARD,SRC-1,SUCCESS,c-1,QL-01,\"{\"\"a\"\":1}\""), csv);
    }
}
