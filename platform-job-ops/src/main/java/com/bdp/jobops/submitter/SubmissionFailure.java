package com.bdp.jobops.submitter;
public class SubmissionFailure extends RuntimeException {
    private final boolean ambiguous;
    public SubmissionFailure(boolean ambiguous,String safeMessage) {super(safeMessage);this.ambiguous=ambiguous;}
    public boolean isAmbiguous() {return ambiguous;}
}
