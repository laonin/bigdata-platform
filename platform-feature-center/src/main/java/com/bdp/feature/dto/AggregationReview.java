package com.bdp.feature.dto;

/** Derived from saved scripts. Null means unknown, never a claim of equivalence. */
public record AggregationReview(String declared, String realtime, String offline,
                                boolean conflict, boolean canAlign,
                                String suggestedName, String suggestedCode) {}
