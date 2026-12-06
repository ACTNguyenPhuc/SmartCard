package com.smartresident.audit;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AuditJsonTest {

    @Test
    void sensitiveKeysAreRemovedIncludingNestedAndVariants() {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("newPin", "123456");
        inner.put("keep", "ok");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("pin", "123456");
        d.put("PIN", "1");
        d.put("password", "secret!");
        d.put("new_password", "x");
        d.put("passwordHash", "$2a$10$...");
        d.put("puk", "87654321");
        d.put("private_key", "abc");
        d.put("privateKey", "abc");
        d.put("nonce", "00ff");
        d.put("secret", "s");
        d.put("clientSecret", "s");
        d.put("nested", inner);
        d.put("list", List.of(Map.of("password", "p", "name", "n")));
        d.put("operation", "CARD_AUTH");
        d.put("nonceHash", "aa");       // băm thì được giữ
        d.put("pinTriesLeft", 2);       // không phải PIN
        d.put("mapping", "m");
        String json = AuditJson.toJson(d);
        for (String bad : new String[]{"123456", "secret!", "87654321", "\"pin\"", "password", "privateKey", "private_key",
                "\"nonce\"", "\"secret\"", "newPin"}) {
            assertFalse(json.contains(bad), bad + " lọt vào " + json);
        }
        assertTrue(json.contains("\"operation\":\"CARD_AUTH\""), json);
        assertTrue(json.contains("\"keep\":\"ok\""), json);
        assertTrue(json.contains("\"name\":\"n\""), json);
        assertTrue(json.contains("\"nonceHash\":\"aa\""), json);
        assertTrue(json.contains("\"pinTriesLeft\":2"), json);
        assertTrue(json.contains("\"mapping\":\"m\""), json);
    }

    @Test
    void sanitizeDoesNotMutateInput() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("pin", "1234");
        d.put("a", 1);
        AuditJson.sanitize(d);
        assertTrue(d.containsKey("pin"));
    }

    @Test
    void escapesProperly() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("q", "dấu \" nháy, \\ gạch, \n xuống dòng, \t tab, \u0001 điều khiển");
        d.put("n", null);
        d.put("b", true);
        d.put("num", 12L);
        d.put("arr", new int[]{1, 2});
        d.put("bytes", new byte[]{1, 2, 3});
        d.put("chars", "123456".toCharArray());
        String j = AuditJson.toJson(d);
        assertEquals("{\"q\":\"dấu \\\" nháy, \\\\ gạch, \\n xuống dòng, \\t tab, \\u0001 điều khiển\","
                + "\"n\":null,\"b\":true,\"num\":12,\"arr\":[1,2],\"bytes\":\"[bytes:3]\",\"chars\":\"[redacted]\"}", j);
    }

    @Test
    void nullAndEmpty() {
        assertEquals("{}", AuditJson.toJson(null));
        assertEquals("{}", AuditJson.toJson(Map.of()));
    }
}
