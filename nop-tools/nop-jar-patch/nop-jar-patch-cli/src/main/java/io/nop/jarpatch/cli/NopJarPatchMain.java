package io.nop.jarpatch.cli;

import io.nop.jarpatch.core.JarPatchException;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Entry point contract (design §9.5): {@link #run(String[])} returns an int and
 * is the only path {@code nop-cli jar-patch} may call — never {@link #main} and
 * never {@code System.exit} from library code. The standalone CLI {@code main}
 * is the only place allowed to exit the process.
 *
 * Wave 1 placeholder: full command surface lands in Wave 6 (roadmap WI44).
 * Until then every invocation fails loudly with exit code 3 — silently
 * accepting and doing nothing is forbidden (Anti-Hollow rule).
 */
public final class NopJarPatchMain {
    /** Exit code used while the command surface is not yet implemented. */
    public static final int EXIT_NOT_IMPLEMENTED = 3;

    private NopJarPatchMain() {
    }

    public static int run(String[] args) {
        return run(args, System.out, System.err);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        err.println("not yet implemented: nop-jar-patch command surface (roadmap Wave 6 WI44); "
                + "arguments received: " + (args == null ? 0 : args.length));
        return EXIT_NOT_IMPLEMENTED;
    }

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (JarPatchException e) {
            System.err.println("error [" + e.getErrorCode() + "]: " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }
}
