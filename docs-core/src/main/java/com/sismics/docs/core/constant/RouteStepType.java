package com.sismics.docs.core.constant;

/**
 * Route step types.
 *
 * @author bgamard 
 */
public enum RouteStepType {
    /**
     * Approval step with 2 choices.
     */
    APPROVE,
    
    /**
     * Simple validation step, no possible choice.
     */
    VALIDATE,

    /**
     * Notification-only step (no signing required; auto-notifies and immediately advances).
     */
    NOTIFY,

    /**
     * System automatic step that activates the initiator's pre-configured delegate(s)
     * for the workflow's date range upon approval, or auto-skips if no delegate is configured.
     */
    ACTIVATE_DELEGATION
}
