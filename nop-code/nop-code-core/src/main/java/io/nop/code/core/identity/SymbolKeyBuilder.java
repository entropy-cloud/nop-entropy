package io.nop.code.core.identity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeSymbolKind;

/**
 * Builder for {@link SymbolKey}. Every analyzer uses this builder instead of assembling the key
 * string by hand, so the field order and escaping stay identical across languages.
 */
public final class SymbolKeyBuilder {
    private String language;
    private String kind;
    private String declaringTypeFqn = "";
    private String memberName = "";
    private final List<String> erasedParamTypes = new ArrayList<>();
    private int occurrenceOrdinal;

    private SymbolKeyBuilder() {
    }

    public static SymbolKeyBuilder create() {
        return new SymbolKeyBuilder();
    }

    public SymbolKeyBuilder language(CodeLanguage value) {
        this.language = value == null ? null : value.name();
        return this;
    }

    public SymbolKeyBuilder language(String value) {
        this.language = value;
        return this;
    }

    public SymbolKeyBuilder kind(CodeSymbolKind value) {
        this.kind = value == null ? null : value.name();
        return this;
    }

    public SymbolKeyBuilder kind(String value) {
        this.kind = value;
        return this;
    }

    public SymbolKeyBuilder declaringTypeFqn(String value) {
        this.declaringTypeFqn = value == null ? "" : value;
        return this;
    }

    public SymbolKeyBuilder memberName(String value) {
        this.memberName = value == null ? "" : value;
        return this;
    }

    public SymbolKeyBuilder param(String erasedDescriptor) {
        this.erasedParamTypes.add(erasedDescriptor == null ? "" : erasedDescriptor);
        return this;
    }

    public SymbolKeyBuilder params(List<String> erasedDescriptors) {
        this.erasedParamTypes.clear();
        if (erasedDescriptors != null) {
            for (String descriptor : erasedDescriptors)
                this.erasedParamTypes.add(descriptor == null ? "" : descriptor);
        }
        return this;
    }

    public SymbolKeyBuilder params(String... erasedDescriptors) {
        return params(erasedDescriptors == null ? null : Arrays.asList(erasedDescriptors));
    }

    public SymbolKeyBuilder occurrenceOrdinal(int value) {
        this.occurrenceOrdinal = value;
        return this;
    }

    public SymbolKey build() {
        if (language == null || language.isEmpty())
            throw new IllegalStateException("symbol key requires a language");
        if (kind == null || kind.isEmpty())
            throw new IllegalStateException("symbol key requires a kind");
        return new SymbolKey(language, kind, declaringTypeFqn, memberName, erasedParamTypes,
                occurrenceOrdinal);
    }
}
