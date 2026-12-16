package com.traderakshak.service.support;

/** A support-desk refusal with its HTTP status (400, 403, 404 or 409, as design C5 lists). */
public class SupportException extends RuntimeException {
    private final int status;
    private final String code;

    public SupportException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int getStatus() { return status; }
    public String getCode() { return code; }
}
