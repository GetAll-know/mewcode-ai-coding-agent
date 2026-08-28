package com.codepilot.memory.v2.extraction;

public final class CandidateValidationException extends Exception {
    private final String code;

    public CandidateValidationException(String code, String message) {
        super(message);
        this.code = code;
    }

    public CandidateValidationException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
