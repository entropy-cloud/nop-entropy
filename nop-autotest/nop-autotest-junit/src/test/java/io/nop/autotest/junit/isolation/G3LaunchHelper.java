import io.nop.api.core.config.IsolatedConfigContext;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Runs the JUnit Platform Launcher entirely inside the isolated ClassLoader so
 * ServiceLoader(TestEngine), Launcher and the test class share the same loader.
 */
public class G3LaunchHelper {
    public interface SummaryInfo {
        int getTestsFound();
        int getSucceeded();
        int getFailed();
        String getFailureDetails();
    }

    public static final class SummaryInfoImpl implements SummaryInfo {
        private final int testsFound;
        private final int succeeded;
        private final int failed;
        private final String failureDetails;

        public SummaryInfoImpl(TestExecutionSummary summary) {
            this.testsFound = (int) summary.getTestsFoundCount();
            this.succeeded = (int) summary.getTestsSucceededCount();
            this.failed = (int) summary.getTestsFailedCount();
            StringBuilder sb = new StringBuilder();
            for (TestExecutionSummary.Failure f : summary.getFailures())
                sb.append(String.valueOf(f.getException())).append('\n');
            this.failureDetails = sb.toString();
        }

        @Override
        public int getTestsFound() {
            return testsFound;
        }

        @Override
        public int getSucceeded() {
            return succeeded;
        }

        @Override
        public int getFailed() {
            return failed;
        }

        @Override
        public String getFailureDetails() {
            return failureDetails;
        }
    }

    public static SummaryInfo execute(Class<?> testClass, Map<String, String> view,
                                      Supplier<Object> body) {
        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClass(testClass)).build();
        Launcher launcher = LauncherFactory.create();
        SummaryGeneratingListener listener = new SummaryGeneratingListener();
        launcher.registerTestExecutionListeners(listener);
        IsolatedConfigContext.run(view, () -> {
            body.get();
            launcher.execute(request);
            return null;
        });
        return new SummaryInfoImpl(listener.getSummary());
    }
}
