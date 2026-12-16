package com.nexus.aiops.target.service;

public class LlmGatewayClientException extends RuntimeException {
    private final int httpStatus;

    public LlmGatewayClientException(int httpStatus, String message) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
