package com.bdp.jobops.submitter;
import com.bdp.common.exception.BdpException;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.net.URI;
import java.util.*;
@Component
public class RuntimeArguments {
    private final boolean devMode; private final String callback; private final String checkpointDir;
    public RuntimeArguments(@Value("${bdp.security.dev-mode:false}") boolean devMode,
            @Value("${bdp.platform.public-url:}") String callback,@Value("${bdp.flink.checkpoint-dir:}") String checkpointDir) {
        this.devMode=devMode;this.callback=callback;this.checkpointDir=checkpointDir;
    }
    public boolean isConfiguredCallback(Map<String,Object> options) {
        return Objects.equals(callback, options.get("platformCallbackUrl"));
    }
    public String validateCallback(Map<String,Object> options) {
        String url=String.valueOf(options.getOrDefault("platformCallbackUrl",callback));
        URI uri;
        try {uri=URI.create(url);} catch(Exception ex) {throw new BdpException("INSECURE_CALLBACK_URL","Valid callback URL required",400);}
        if(uri.getHost()==null || uri.getUserInfo()!=null || uri.getRawQuery()!=null || uri.getFragment()!=null
                || (!"https".equalsIgnoreCase(uri.getScheme()) && !(devMode && "http".equalsIgnoreCase(uri.getScheme()))))
            throw new BdpException("INSECURE_CALLBACK_URL","Callback URL must use HTTPS outside dev mode",400);
        return url;
    }
    public List<String> build(SubmissionContext c) {
        String url=validateCallback(c.options());
        List<String> a=new ArrayList<>();
        add(a,"attempt-id",c.attempt().getId());add(a,"job-id",c.job().getId());add(a,"job-name",c.job().getJobName());
        add(a,"parallelism",c.attempt().getParallelism());add(a,"platform-callback-url",url);
        add(a,"poll-interval-ms",c.options().getOrDefault("pollIntervalMs",5000));
        add(a,"checkpoint-interval-ms",c.options().getOrDefault("checkpointIntervalMs",30000));
        add(a,"checkpoint-timeout-ms",c.options().getOrDefault("checkpointTimeoutMs",60000));
        add(a,"checkpoint-min-pause-ms",c.options().getOrDefault("checkpointMinPauseMs",5000));
        add(a,"state-ttl-days",c.options().getOrDefault("stateTtlDays",35));
        add(a,"checkpoint-mode","EXACTLY_ONCE");
        if(!checkpointDir.isBlank()) add(a,"checkpoint-dir",checkpointDir);
        return a;
    }
    private static void add(List<String> a,String k,Object v) {a.add("--"+k);a.add(String.valueOf(v));}
}
