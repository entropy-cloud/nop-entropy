package io.nop.stream.core.common.state.backend;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DA-F6 (plan 2026-11-29-3): reserved-key guard for MapState container snapshots.
 * A user map whose keys collide with the wrapper protocol keys
 * ({@code nopContainerType}/{@code nopItems}/{@code nopEntries}/element-type keys)
 * would silently corrupt the snapshot (wrapper entries shadow user data; decode
 * loses rows). The encode side now fails typed instead.
 */
public class ContainerValueCodecReservedKeyTest {

    @Test
    public void userMapWithReservedKeyFailsTypedOnEncode() {
        Map<Object, Object> user = new LinkedHashMap<>();
        user.put("k1", "v1");
        user.put(ContainerValueCodec.CONTAINER_TYPE_KEY, "poison");
        // the typed failure must fire BEFORE any wrapper construction — the
        // snapshot side fails fast, nothing is written
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> ContainerValueCodec.encode(user));
        assertTrue(ex.getMessage().contains("reserved snapshot wrapper key"),
                "message names the guard: " + ex.getMessage());
        assertTrue(ex.getMessage().contains(ContainerValueCodec.CONTAINER_TYPE_KEY),
                "message names the colliding key: " + ex.getMessage());
    }

    @Test
    public void everyReservedKeyIsGuarded() {
        String[] reserved = {
                ContainerValueCodec.CONTAINER_TYPE_KEY, ContainerValueCodec.ELEMENT_TYPE_KEY,
                ContainerValueCodec.KEY_ELEMENT_TYPE_KEY, ContainerValueCodec.VALUE_ELEMENT_TYPE_KEY,
                ContainerValueCodec.ITEMS_KEY, ContainerValueCodec.ENTRIES_KEY};
        for (String key : reserved) {
            Map<Object, Object> user = new LinkedHashMap<>();
            user.put(key, "poison");
            assertThrows(IllegalStateException.class, () -> ContainerValueCodec.encode(user),
                    "reserved key " + key + " must be guarded");
        }
    }

    @Test
    public void ordinaryMapsStillRoundTrip() {
        Map<Object, Object> user = new LinkedHashMap<>();
        user.put("k1", "v1");
        user.put(42, List.of("nested"));
        Object encoded = ContainerValueCodec.encode(user);
        assertTrue(encoded instanceof Map);
        assertEquals("map",
                ((Map<?, ?>) encoded).get(ContainerValueCodec.CONTAINER_TYPE_KEY));
        // non-container values pass through unchanged
        assertEquals("plain", ContainerValueCodec.encode("plain"));
    }
}
