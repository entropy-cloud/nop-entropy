package io.nop.code.core.identity;

import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.Test;

import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeSymbolKind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase-1 proof of the symbol identity contract: the builder is byte-deterministic, field
 * boundaries survive separator characters, generic erasure and overloads distinguish keys,
 * and the same FQN in two index scopes yields two ids.
 */
public class TestSymbolIdentity {

    private static SymbolKey method(String owner, String name, String... params) {
        return SymbolKeyBuilder.create()
                .language(CodeLanguage.JAVA)
                .kind(CodeSymbolKind.METHOD)
                .declaringTypeFqn(owner)
                .memberName(name)
                .params(params)
                .build();
    }

    @Test
    public void testEncodingIsDeterministic() {
        SymbolKey a = method("com.foo.Bar", "run", "I", "Ljava/lang/String;");
        SymbolKey b = method("com.foo.Bar", "run", "I", "Ljava/lang/String;");
        assertEquals(a, b);
        assertEquals(a.encode(), b.encode());
        assertEquals(a.hashCode(), b.hashCode());
        assertEquals(SymbolIds.symbolId("code-0123456789abcdef", a),
                SymbolIds.symbolId("code-0123456789abcdef", b));
    }

    @Test
    public void testEncodingHasVersionAndLengthPrefixedFields() {
        String encoded = method("com.foo.Bar", "run", "I").encode();
        assertTrue(encoded.startsWith(SymbolKey.VERSION + "|"), encoded);
        assertTrue(encoded.contains("|4:JAVA|"), encoded);
        assertTrue(encoded.contains("|6:METHOD|"), encoded);
        assertTrue(encoded.contains("|11:com.foo.Bar|"), encoded);
        assertTrue(encoded.contains("|3:run|"), encoded);
    }

    @Test
    public void testSeparatorCharactersCannotShiftFieldBoundaries() {
        // "a|b" + member "c" must not collide with owner "a" + member "b|c"
        SymbolKey left = method("a|b", "c");
        SymbolKey right = method("a", "b|c");
        assertNotEquals(left.encode(), right.encode());
        assertNotEquals(SymbolIds.symbolId("code-x", left), SymbolIds.symbolId("code-x", right));

        // nested separator in the parameter list is likewise unambiguous
        SymbolKey p1 = method("a", "m", "x,y", "z");
        SymbolKey p2 = method("a", "m", "x", "y,z");
        assertNotEquals(p1.encode(), p2.encode());
    }

    @Test
    public void testUnicodeFieldLengthIsStable() {
        SymbolKey key = method("com.foo.类型", "方法");
        assertEquals(key.encode(), method("com.foo.类型", "方法").encode());
        assertNotEquals(key.encode(), method("com.foo.类型", "方法2").encode());
    }

    @Test
    public void testErasureAndOverloads() {
        assertEquals("Ljava/util/Map;", JvmNames.descriptorOf("java.util.Map<String, java.util.List<Integer>>"));
        assertEquals("Ljava/util/List;", JvmNames.descriptorOf("java.util.List<? extends Number>"));
        assertEquals("[Ljava/lang/String;", JvmNames.descriptorOf("java.lang.String..."));
        assertEquals("[[I", JvmNames.descriptorOf("int[][]"));
        assertEquals("I", JvmNames.descriptorOf("int"));
        assertEquals("Ljava/util/List;", JvmNames.descriptorOf("Ljava/util/List;"));

        SymbolKey listOverload = method("com.foo.Bar", "run", JvmNames.descriptorOf("java.util.List<String>"));
        SymbolKey setOverload = method("com.foo.Bar", "run", JvmNames.descriptorOf("java.util.Set<String>"));
        SymbolKey erasedListOverload = method("com.foo.Bar", "run", JvmNames.descriptorOf("java.util.List<Integer>"));
        assertNotEquals(listOverload, setOverload);
        assertEquals(listOverload, erasedListOverload); // erasure drops the type argument
    }

    @Test
    public void testInnerClassBinaryNames() {
        assertEquals("com.foo.Bar", JvmNames.binaryName("com.foo", "Bar"));
        assertEquals("com.foo.Bar$Inner",
                JvmNames.binaryName("com.foo", Arrays.asList("Bar", "Inner")));
        assertEquals("Bar$Inner", JvmNames.binaryName("", Arrays.asList("Bar", "Inner")));
        assertThrows(IllegalArgumentException.class, () -> JvmNames.binaryName("com.foo", Collections.emptyList()));
    }

    @Test
    public void testSameFqnAcrossModulesGetsDistinctIdsButSameKey() {
        SymbolKey key = method("com.foo.Bar", "run", "I");
        String moduleA = SymbolIds.symbolId("code-aaaaaaaaaaaaaaaa", key);
        String moduleB = SymbolIds.symbolId("code-bbbbbbbbbbbbbbbb", key);
        assertEquals(key, method("com.foo.Bar", "run", "I"));
        assertNotEquals(moduleA, moduleB);
        assertEquals(SymbolIds.ID_LENGTH, moduleA.length());
        assertEquals(SymbolIds.ID_LENGTH, moduleB.length());
    }

    @Test
    public void testReservedMemberNames() {
        SymbolKey ctor = method("com.foo.Bar", JvmNames.CONSTRUCTOR, "I");
        SymbolKey staticInit = method("com.foo.Bar", JvmNames.STATIC_INIT);
        SymbolKey lambda = method("com.foo.Bar", JvmNames.LAMBDA);
        assertNotEquals(ctor, staticInit);
        assertNotEquals(staticInit, lambda);
        assertNotEquals(ctor, lambda);
        assertTrue(ctor.encode().contains("<init>"));
    }

    @Test
    public void testOccurrenceOrdinalDistinguishesDuplicates() {
        SymbolKey first = SymbolKeyBuilder.create().language(CodeLanguage.JAVA)
                .kind(CodeSymbolKind.FUNCTION).declaringTypeFqn("com.foo.Bar").memberName(JvmNames.LAMBDA)
                .occurrenceOrdinal(0).build();
        SymbolKey second = SymbolKeyBuilder.create().language(CodeLanguage.JAVA)
                .kind(CodeSymbolKind.FUNCTION).declaringTypeFqn("com.foo.Bar").memberName(JvmNames.LAMBDA)
                .occurrenceOrdinal(1).build();
        assertNotEquals(first.encode(), second.encode());
    }

    @Test
    public void testParseRoundTripsAndBumpsOccurrence() {
        SymbolKey original = method("com.foo.Bar", "run", "I", "Ljava/lang/String;");
        SymbolKey parsed = SymbolKey.parse(original.encode());
        assertEquals(original, parsed);
        assertEquals(original.encode(), parsed.encode());
        assertEquals(0, parsed.getOccurrenceOrdinal());
        SymbolKey bumped = parsed.withOccurrenceOrdinal(1);
        assertEquals(1, bumped.getOccurrenceOrdinal());
        assertNotEquals(original.encode(), bumped.encode());
        assertEquals(original.getErasedParamTypes(), bumped.getErasedParamTypes());
        assertThrows(IllegalArgumentException.class, () -> SymbolKey.parse("v2|bad"));
        assertThrows(IllegalArgumentException.class, () -> SymbolKey.parse("v1|3:JAV"));
    }

    @Test
    public void testBuilderRequiresLanguageAndKind() {
        assertThrows(IllegalStateException.class, () -> SymbolKeyBuilder.create().kind(CodeSymbolKind.CLASS).build());
        assertThrows(IllegalStateException.class,
                () -> SymbolKeyBuilder.create().language(CodeLanguage.JAVA).build());
    }
}
