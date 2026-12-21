package io.nop.treesitter;

import io.nop.treesitter.subtree.SubtreeArena;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-nop-treesitter-01: the tree-level caches are exposed through narrow
 * typed accessors — callers can read/publish entries but cannot clear or
 * poison the whole map, and a hidden-count fill never mutates an array that
 * a reader already observes.
 */
class TSTreeCacheAccessTest {

    private TSTree newTree() throws Exception {
        var ctor = TSTree.class.getDeclaredConstructor(
                io.nop.treesitter.language.Language.class,
                SubtreeArena.class, int.class, byte[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(null, new SubtreeArena(), 0, null);
    }

    @Test
    void hiddenCountFillReplacesInsteadOfMutating() throws Exception {
        TSTree tree = newTree();
        assertNull(tree.hiddenCount(42));
        tree.updateHiddenCount(42, 0, 3);
        int[] published = tree.hiddenCount(42);
        assertEquals(3, published[0]);
        assertEquals(-1, published[1]);

        // filling the second slot must not change the array a reader holds
        tree.updateHiddenCount(42, 1, 7);
        assertEquals(-1, published[1], "published array must never mutate");
        int[] updated = tree.hiddenCount(42);
        assertEquals(3, updated[0]);
        assertEquals(7, updated[1]);
    }

    @Test
    void childTableCachePublishesFirstWinner() throws Exception {
        TSTree tree = newTree();
        assertNull(tree.childTable(7));
        int[] first = {1, 2, 3};
        tree.cacheChildTable(7, first);
        int[] second = {9, 9};
        tree.cacheChildTable(7, second);
        assertSame(first, tree.childTable(7), "first published table wins");
        assertEquals(3, tree.childTable(7).length);
        assertTrue(tree.hiddenCount(99) == null);
    }
}
