package com.sismics.rest.exception;

import jakarta.json.Json;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * Unauthorized access to the resource exception.
 *
 * @author jtremeaux
 */
public class ForbiddenClientException extends WebApplicationException {
    /**
     * Serial UID.
     */
    private static final long serialVersionUID = 1L;

    /**
     * Constructor of ForbiddenClientException.
     */
    public ForbiddenClientException() {
        this("ForbiddenError", "You don't have access to this resource");
    }

    /**
     * Constructor of ForbiddenClientException with custom error type and message.
     *
     * @param type Error type
     * @param message Error message
     */
    public ForbiddenClientException(String type, String message) {
        super(Response.status(Status.FORBIDDEN)
            .type(MediaType.APPLICATION_JSON)
            .entity(Json.createObjectBuilder()
                .add("type", type)
                .add("message", message).build()).build());
    }
}
