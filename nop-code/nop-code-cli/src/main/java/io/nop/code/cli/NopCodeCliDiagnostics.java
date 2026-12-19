package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.ApiStringHelper;

import java.io.PrintStream;
import java.io.PrintWriter;

/**
 * stderr-only diagnostics. stdout is reserved for the single payload document.
 */
final class NopCodeCliDiagnostics {
    private NopCodeCliDiagnostics() {
    }

    static void print(Exception ex, boolean stacktrace) {
        print(ex, stacktrace, System.err);
    }

    static void print(Exception ex, boolean stacktrace, PrintWriter err) {
        if (ex instanceof NopException) {
            NopException nop = (NopException) ex;
            err.println("nop-code: error: " + message(nop) + " (code=" + nop.getErrorCode() + ")");
        } else {
            String message = ex.getMessage();
            err.println("nop-code: error: "
                    + (message == null ? ex.getClass().getName() : oneLine(message)));
        }
        if (stacktrace) {
            ex.printStackTrace(err);
        }
        err.flush();
    }

    static void print(Exception ex, boolean stacktrace, PrintStream err) {
        print(ex, stacktrace, new PrintWriter(err));
    }

    private static String message(NopException ex) {
        String description = ex.getDescription();
        if (description == null) {
            return ex.getErrorCode();
        }
        try {
            return oneLine(ApiStringHelper.renderTemplate(description, ex::getParam));
        } catch (Exception ignored) {
            return oneLine(description);
        }
    }

    private static String oneLine(String text) {
        return text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }
}
