package com.monarret.backend.service;

public enum FeedHealth {
    // No successful poll of both feeds since startup
    STARTING,
    HEALTHY,
    // A feed has brought no new data within StmPoller.feedStaleAfter(): not reachable, or repeating itself
    DOWN
}
