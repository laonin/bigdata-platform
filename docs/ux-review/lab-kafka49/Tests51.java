import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import java.io.PrintWriter;

public class Tests51 {
    public static void main(String[] args) {
        var listener=new SummaryGeneratingListener();
        var request=LauncherDiscoveryRequestBuilder.request().selectors(
            DiscoverySelectors.selectClass("com.bdp.explorer.kafka.KafkaBrowsePageTest"),
            DiscoverySelectors.selectClass("com.bdp.explorer.kafka.KafkaMessageDecoderTest")).build();
        LauncherFactory.create().execute(request,listener);
        var summary=listener.getSummary();
        var out=new PrintWriter(System.out,true);
        summary.printTo(out);
        summary.printFailuresTo(out);
        if(summary.getTestsSucceededCount()==0 || summary.getTotalFailureCount()!=0 ||
                summary.getTestsFoundCount()!=summary.getTestsSucceededCount()) throw new AssertionError();
    }
}
