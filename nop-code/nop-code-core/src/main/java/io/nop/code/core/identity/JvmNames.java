package io.nop.code.core.identity;

import java.util.List;

/**
 * JVM naming helpers shared by the analyzers.
 *
 * <p>Binary type names use {@code $} for nested types ({@code com.foo.Bar$Inner}), and erased
 * parameter types are JVM descriptors ({@code Ljava/util/List;}, {@code I},
 * {@code [Ljava/lang/String;}). Generic arguments are erased before a descriptor is built.
 */
public final class JvmNames {
    public static final String CONSTRUCTOR = "<init>";
    public static final String STATIC_INIT = "<clinit>";
    public static final String LAMBDA = "<lambda>";

    private JvmNames() {
    }

    /** Binary name of a top-level type: {@code com.foo} + {@code Bar} -> {@code com.foo.Bar}. */
    public static String binaryName(String packageName, String simpleName) {
        if (simpleName == null || simpleName.isEmpty())
            throw new IllegalArgumentException("simple name must not be empty");
        return packageName == null || packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
    }

    /**
     * Binary name of a (possibly nested) type from its enclosing chain:
     * {@code com.foo}, {@code [Bar, Inner]} -> {@code com.foo.Bar$Inner}.
     */
    public static String binaryName(String packageName, List<String> typeChain) {
        if (typeChain == null || typeChain.isEmpty())
            throw new IllegalArgumentException("type chain must not be empty");
        StringBuilder sb = new StringBuilder(binaryName(packageName, typeChain.get(0)));
        for (int i = 1; i < typeChain.size(); i++) {
            String part = typeChain.get(i);
            if (part == null || part.isEmpty())
                throw new IllegalArgumentException("type chain contains an empty name");
            sb.append('$').append(part);
        }
        return sb.toString();
    }

    /** Removes generic arguments: {@code Map<String, List<Integer>>} -> {@code Map}. */
    public static String stripGenerics(String typeName) {
        if (typeName == null)
            return "";
        StringBuilder sb = new StringBuilder(typeName.length());
        int depth = 0;
        for (int i = 0; i < typeName.length(); i++) {
            char c = typeName.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                if (depth > 0)
                    depth--;
            } else if (depth == 0) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    /**
     * Erased JVM descriptor of a type name. An already-formed descriptor is returned unchanged.
     * Varargs are normalized to arrays. Nested canonical names ({@code a.b.Outer.Inner}) cannot
     * be recognized reliably from text alone; callers with a resolved type should pass its
     * descriptor instead.
     */
    public static String descriptorOf(String typeName) {
        String text = stripGenerics(typeName);
        if (text.isEmpty())
            return "";
        if (isDescriptor(text))
            return text;
        if (text.endsWith("..."))
            text = text.substring(0, text.length() - 3) + "[]";
        int dimensions = 0;
        while (text.endsWith("[]")) {
            dimensions++;
            text = text.substring(0, text.length() - 2).trim();
        }
        String base = primitiveDescriptor(text);
        if (base == null)
            base = "L" + text.replace('.', '/') + ";";
        StringBuilder sb = new StringBuilder(dimensions + base.length());
        for (int i = 0; i < dimensions; i++)
            sb.append('[');
        return sb.append(base).toString();
    }

    private static boolean isDescriptor(String text) {
        if (text.length() == 1)
            return "VZBSCIJFD".indexOf(text.charAt(0)) >= 0;
        if (text.startsWith("["))
            return true;
        return text.length() > 2 && text.charAt(0) == 'L' && text.endsWith(";");
    }

    private static String primitiveDescriptor(String name) {
        switch (name) {
            case "void":
                return "V";
            case "boolean":
                return "Z";
            case "byte":
                return "B";
            case "char":
                return "C";
            case "short":
                return "S";
            case "int":
                return "I";
            case "long":
                return "J";
            case "float":
                return "F";
            case "double":
                return "D";
            default:
                return null;
        }
    }
}
