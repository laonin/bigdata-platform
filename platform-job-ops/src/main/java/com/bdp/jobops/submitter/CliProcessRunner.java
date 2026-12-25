package com.bdp.jobops.submitter;
import java.time.Duration;
import java.util.*;
public interface CliProcessRunner {
    record Result(int exitCode,String output) {
        @Override public String toString() {return "CliResult[exitCode="+exitCode+", output=REDACTED]";}
    }
    Result run(List<String> command, Map<String,String> environment, String stdin, Duration timeout) throws Exception;
}
