/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.stream.format.avro;

/**
 * WI18 (plan 2341): module-level exception for the Avro format layer (typed error
 * face: registry unreachable, invalid wire format, schema evolution failure).
 */
public class StreamAvroException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** BS-6: structured HTTP status for registry failures (0 = not HTTP-related). */
    private transient int statusCode;

    public StreamAvroException(String message) {
        super(message);
    }

    public StreamAvroException(String message, Throwable cause) {
        super(message, cause);
    }

    /** BS-6: attaches the structured HTTP status code (chaining-friendly). */
    public StreamAvroException withStatusCode(int statusCode) {
        this.statusCode = statusCode;
        return this;
    }

    /** BS-6: the structured HTTP status carried by a registry failure (0 = none). */
    public int getStatusCode() {
        return statusCode;
    }
}
