package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;

/** A refusal the Strategy Builder's page can show as it is: the HTTP status, a sentence, and the validation messages. */
@Getter
public class SbException extends RuntimeException {

    private final int status;
    private final JsonNode details;

    public SbException(int status, String message, JsonNode details) {
        super(message);
        this.status = status;
        this.details = details;
    }

    public SbException(int status, String message) { this(status, message, null); }
}
