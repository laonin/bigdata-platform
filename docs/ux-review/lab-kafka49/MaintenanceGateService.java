package com.bdp.cluster.service;

/** This lab has no maintenance state. Only the private fixture accepts writes. */
public final class MaintenanceGateService {
    public void assertReadyForMutation(){
        if (!"1".equals(System.getenv("LAB_K49"))) throw new AssertionError();
    }
}
