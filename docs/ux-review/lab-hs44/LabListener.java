import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import static java.nio.charset.StandardCharsets.UTF_8;
import javax.security.sasl.AuthenticationException;
import org.apache.spark.scheduler.*;
import org.apache.spark.sql.hive.thriftserver.ui.*;

// Isolated Spark 3.2.4 only. Observe jobs without changing task behavior.
public final class LabListener extends SparkListener
        implements org.apache.hive.service.auth.PasswdAuthenticationProvider {
    private static byte[] expected;
    public static void main(String[] args) throws Exception {
        try (BufferedReader pipe = new BufferedReader(new InputStreamReader(System.in, UTF_8))) {
            System.setProperty("hive.server2.keystore.password", pipe.readLine());
            expected = pipe.readLine().getBytes(UTF_8);
        }
        org.apache.spark.sql.hive.thriftserver.HiveThriftServer2.main(args);
    }

    public void Authenticate(String user, String password) throws AuthenticationException {
        if (!"hs44".equals(user) || expected == null ||
            !MessageDigest.isEqual(expected, password.getBytes(UTF_8)))
            throw new AuthenticationException("Lab authentication failed");
    }

    private static synchronized void log(long timestamp, String event) {
        try {
            Files.writeString(Path.of("events"), timestamp+" "+event+"\n",
                              StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public void onOtherEvent(SparkListenerEvent event) {
        if (event instanceof SparkListenerThriftServerSessionCreated e)
            log(e.startTime(), "session " + e.sessionId());
        if (event instanceof SparkListenerThriftServerSessionClosed e)
            log(e.finishTime(), "disconnect " + e.sessionId());
        if (event instanceof SparkListenerThriftServerOperationStart e)
            log(e.startTime(), "operation " + e.id());
        if (event instanceof SparkListenerThriftServerOperationCanceled e)
            log(e.finishTime(), "cancelOp " + e.id());
        if (event instanceof SparkListenerThriftServerOperationClosed e)
            log(System.currentTimeMillis(), "closeOp " + e.id());
    }
    public void onJobStart(SparkListenerJobStart e) {
        log(e.time(), "job " + e.jobId() + " " + e.properties().getProperty("spark.jobGroup.id", "-")
            + " " + e.stageIds().mkString(","));
    }
    public void onJobEnd(SparkListenerJobEnd e) {
        boolean cancelled = e.jobResult() instanceof JobFailed failed &&
            String.valueOf(failed.exception().getMessage()).toLowerCase(java.util.Locale.ROOT).contains("cancel");
        log(e.time(), "end " + e.jobId() + " " + (cancelled ? "cancelled" : e.jobResult().getClass().getSimpleName()));
    }
    public void onStageSubmitted(SparkListenerStageSubmitted e) {
        log(System.currentTimeMillis(), "stage " + e.stageInfo().stageId() + " " + e.stageInfo().numTasks());
    }
    public void onTaskStart(SparkListenerTaskStart e) {
        log(e.taskInfo().launchTime(), "task " + e.taskInfo().taskId() + " " + e.stageId());
    }
    public void onTaskEnd(SparkListenerTaskEnd e) {
        log(e.taskInfo().finishTime(), "done " + e.taskInfo().taskId() + " " + e.stageId() + " " + e.reason().getClass().getSimpleName());
    }
}
