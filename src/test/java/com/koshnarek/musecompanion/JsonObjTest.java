package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonObjTest {

    @Test
    void emptyObject() {
        assertEquals("{}", new JsonObj().build());
    }

    @Test
    void keepsInsertionOrderAndTypes() {
        assertEquals("{\"a\":\"x\",\"b\":3,\"c\":true,\"d\":2.5}",
                new JsonObj().put("a", "x").put("b", 3).put("c", true).put("d", 2.5).build());
    }

    @Test
    void escapesKeysAndValues() {
        assertEquals("{\"k\\\"q\":\"a\\\"b\\\\c\\n\"}",
                new JsonObj().put("k\"q", "a\"b\\c\n").build());
    }

    @Test
    void nullStringBecomesJsonNull() {
        assertEquals("{\"a\":null}", new JsonObj().put("a", (String) null).build());
    }

    @Test
    void nonFiniteNumbersBecomeNull() {
        assertEquals("{\"a\":null,\"b\":null}",
                new JsonObj().put("a", Double.NaN).put("b", Double.POSITIVE_INFINITY).build());
    }

    @Test
    void putRawNestsBuiltJson() {
        String inner = new JsonObj().put("x", 1).build();
        assertEquals("{\"at\":{\"x\":1},\"list\":[\"a\",\"b\"]}",
                new JsonObj().putRaw("at", inner)
                        .putRaw("list", JsonObj.array(List.of("a", "b"))).build());
    }

    @Test
    void putAllHandlesStringNumberBooleanAndNull() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "v");
        m.put("i", 4);
        m.put("l", 5L);
        m.put("f", 1.5f);
        m.put("b", false);
        m.put("n", null);
        assertEquals("{\"s\":\"v\",\"i\":4,\"l\":5,\"f\":1.5,\"b\":false,\"n\":null}",
                new JsonObj().putAll(m).build());
    }

    @Test
    void emptyArray() {
        assertEquals("[]", JsonObj.array(List.of()));
    }
}
