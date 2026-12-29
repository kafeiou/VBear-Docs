package com.sismics.docs.core.constant;

/**
 * Route step transitions.
 *
 * @author bgamard 
 */
public enum RouteStepTransition {
    /**
     * Route step approved.
     */
    APPROVED,
    
    /**
     * Route step rejected.
     */
    REJECTED,

    /**
     * Route step validated.
     */
    VALIDATED,

    /**
     * Route step cancelled (route cancelled or terminated after a previous step rejection).
     */
    CANCELLED,

    /**
     * Route step automatically skipped (e.g., same reviewer as previous step).
     */
    SKIPPED,

    /**
     * Route step notification sent (non-blocking NOTIFY step).
     */
    NOTIFIED,

    /**
     * Route step automatically activated user delegation(s) (non-blocking ACTIVATE_DELEGATION step).
     */
    ACTIVATED
}
