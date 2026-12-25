package com.bdp.jobops.submitter;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
@Component
public class DefaultCliProcessRunner implements CliProcessRunner {
    @Override public Result run(List<String> command,Map<String,String> environment,String stdin,Duration timeout) throws Exception {
        ProcessBuilder b=new ProcessBuilder(command).redirectErrorStream(true); b.environment().putAll(environment);
        Process p;
        try {p=b.start();} catch(java.io.IOException ex) {throw new SubmissionFailure(false,"CLI process could not be started");}
        var reader=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"bdp-cli-output");t.setDaemon(true);return t;});
        var output=reader.submit(()->{
            var buf=new byte[8192];var captured=new java.io.ByteArrayOutputStream();int n;
            try(var in=p.getInputStream()) {while((n=in.read(buf))!=-1) {if(captured.size()<1048576) captured.write(buf,0,Math.min(n,1048576-captured.size()));}}
            return captured.toString(StandardCharsets.UTF_8);
        });
        try {
            try(var out=p.getOutputStream()) {if(stdin!=null) out.write(stdin.getBytes(StandardCharsets.UTF_8));}
            if(!p.waitFor(timeout.toMillis(),TimeUnit.MILLISECONDS)) throw new SubmissionFailure(true,"CLI submission timed out; reconcile remotely");
            return new Result(p.exitValue(),output.get(5,TimeUnit.SECONDS));
        } finally {
            if(p.isAlive()) {p.descendants().forEach(ProcessHandle::destroyForcibly);p.destroyForcibly();}
            reader.shutdownNow();
        }
    }
}
