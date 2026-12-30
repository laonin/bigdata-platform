import com.bdp.flink.lookup.HBaseConnectionPool;
import java.io.PrintWriter;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

public class Fence48 {
    public static void main(String[] args) throws Exception {
        if (ProcessHandle.current().parent().orElseThrow().pid()!=1
                || !Files.isDirectory(Path.of("server/zk")) || !Files.isDirectory(Path.of("server/data"))
                || !NetworkInterface.networkInterfaces().allMatch(n->n.getName().equals("lo"))) {
            throw new IllegalStateException("Run inside the private namespace");
        }
        try (var pool = new HBaseConnectionPool();
             var admin = pool.getOrCreate("127.0.0.1",2181,"/hbase",6000).getAdmin()) {
            var meta = admin.getClusterMetrics();
            if (meta.getLiveServerMetrics().size()!=1 || admin.listTableNames().length!=0)
                throw new AssertionError("fresh server required");
            String method = "com.bdp.feature.BaselineFenceLiveTest#hbaseRowCasFence";
            System.out.println("fresh HBase " + meta.getHBaseVersion() + " " + meta.getMasterName()
                    + " zero user tables, selected " + method);
            try {
                var request = LauncherDiscoveryRequestBuilder.request()
                        .selectors(DiscoverySelectors.selectMethod(method)).build();
                var listener = new SummaryGeneratingListener();
                LauncherFactory.create().execute(request, listener);
                var summary = listener.getSummary();
                var out = new PrintWriter(System.out,true);
                summary.printTo(out);
                summary.printFailuresTo(out);
                if (summary.getTestsFoundCount()!=1 || summary.getTestsSucceededCount()!=1
                        || summary.getTotalFailureCount()!=0) throw new AssertionError("HBase fence not passed");
            } finally {
                var remaining = admin.listTableNames().length;
                System.out.println("post-test user table count=" + remaining);
                admin.shutdown();
                if (remaining != 0) throw new AssertionError("unexpected remaining tables");
            }
        }
    }
}
