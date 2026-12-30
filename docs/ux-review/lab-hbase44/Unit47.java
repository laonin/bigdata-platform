import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import java.io.PrintWriter;

/** Launch the repository's Jupiter tests directly, without a Maven lifecycle or shared output. */
public final class Unit47 {
    public static void main(String[] args) {
        var tests = LauncherDiscoveryRequestBuilder.request();
        for (String name : args) tests.selectors(DiscoverySelectors.selectClass(name));
        var listener = new SummaryGeneratingListener();
        LauncherFactory.create().execute(tests.build(), listener);
        var summary = listener.getSummary();
        var out = new PrintWriter(System.out, true);
        summary.printTo(out);
        summary.printFailuresTo(out);
        if (summary.getTestsFoundCount() == 0 || summary.getTestsSucceededCount() != summary.getTestsFoundCount()
                || summary.getTotalFailureCount() != 0) throw new AssertionError("JUnit did not pass");
    }
}
