package io.nop.treesitter.compat;

/**
 * Migration bridge for the JNI-embedded tree-sitter API: the parse result.
 * {@code delete()} is a no-op here — the tree is an immutable Java object
 * reclaimed by the GC (no native memory to release).
 */
public final class TSTree {

    private final io.nop.treesitter.TSTree tree;

    /**
     * Lazily computed byte offset of every source line's first byte (index 0
     * is always 0); immutable after the single compute. A cache keyed by this
     * tree because the tree retains its source bytes — consumers that ask for
     * node points ({@link TSNode#getStartPoint()}) pay an O(source) linear
     * scan per query without it, which is quadratic across a file's nodes.
     */
    private volatile int[] lineStarts;

    TSTree(io.nop.treesitter.TSTree tree) {
        this.tree = tree;
    }

    /**
     * The line-start offset table: entry {@code i} is the byte offset of the
     * first byte of line {@code i} (row numbering counts only {@code '\n'}).
     */
    int[] lineIndex() {
        int[] ls = lineStarts;
        if (ls != null) {
            return ls;
        }
        synchronized (this) {
            ls = lineStarts;
            if (ls != null) {
                return ls;
            }
            byte[] source = tree.source();
            int count = 1;
            for (byte b : source) {
                if (b == '\n') {
                    count++;
                }
            }
            int[] table = new int[count];
            int idx = 1;
            for (int i = 0; i < source.length; i++) {
                if (source[i] == '\n') {
                    table[idx++] = i + 1;
                }
            }
            ls = table;
            lineStarts = ls;
            return ls;
        }
    }

    io.nop.treesitter.TSTree tree() {
        return tree;
    }

    io.nop.treesitter.subtree.SubtreeArena arena() {
        return tree.arena();
    }

    io.nop.treesitter.language.Language language() {
        return tree.language();
    }

    byte[] source() {
        return tree.source();
    }

    public io.nop.treesitter.language.Language getLanguage() {
        return tree.language();
    }

    public TSNode getRootNode() {
        return new TSNode(this, tree.rootNode());
    }

    /**
     * Source-compatibility only: the tree is immutable and GC-managed, so this
     * returns {@code this} instead of a native copy.
     */
    public TSTree copy() {
        return this;
    }

    public void delete() {
        // no native resources; GC reclaims
    }
}
