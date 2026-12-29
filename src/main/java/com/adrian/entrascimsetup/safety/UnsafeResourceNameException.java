package com.adrian.entrascimsetup.safety;

/** Thrown when an operation would touch an Entra resource outside our own name prefix. */
public class UnsafeResourceNameException extends RuntimeException {

    public UnsafeResourceNameException(String message) {
        super(message);
    }
}
