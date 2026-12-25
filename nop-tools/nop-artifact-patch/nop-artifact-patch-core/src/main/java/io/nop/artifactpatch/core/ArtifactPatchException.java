package io.nop.artifactpatch.core;

import java.util.Collections;
import java.util.Map;

/**
 * Single exception type for the jar-patch core (design §10.2): carries a stable
 * {@code NJP-*} error code plus English message and optional context params.
 * Silent swallowing of IO or validation failures is forbidden; everything that
 * fails surfaces through this type.
 */
public class ArtifactPatchException extends RuntimeException {
    private final String errorCode;
    private final Map<String, Object> params;

    public ArtifactPatchException(String errorCode, String message) {
        this(errorCode, message, Collections.emptyMap(), null);
    }

    public ArtifactPatchException(String errorCode, String message, Map<String, Object> params) {
        this(errorCode, message, params, null);
    }

    public ArtifactPatchException(String errorCode, String message, Throwable cause) {
        this(errorCode, message, Collections.emptyMap(), cause);
    }

    public ArtifactPatchException(String errorCode, String message, Map<String, Object> params,
            Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.params = params == null ? Collections.emptyMap() : Map.copyOf(params);
    }

    /** Stable {@code NJP-*} code; coarse exit-code mapping happens in the CLI layer. */
    public String getErrorCode() {
        return errorCode;
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public ArtifactPatchException param(String name, Object value) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(params);
        copy.put(name, value);
        return new ArtifactPatchException(errorCode, getMessage(), copy, getCause());
    }
}
