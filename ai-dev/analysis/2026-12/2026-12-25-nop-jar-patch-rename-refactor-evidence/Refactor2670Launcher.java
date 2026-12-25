import io.nop.core.initialize.CoreInitialization;
import io.nop.core.CoreConstants;
import io.nop.refactor.core.cli.NopRefactorCli;

public class Refactor2670Launcher {
    public static void main(String[] args) {
        if (!CoreInitialization.isInitialized()) {
            CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
        }
        int code = NopRefactorCli.run(args, System.out, System.err);
        System.exit(code);
    }
}
