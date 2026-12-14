package com.fixprice.fix;

/** An incoming message failed validation (garbled, wrong length or checksum). */
public final class FixDecodeException extends Exception {
    public FixDecodeException(String message) {
        super(message);
    }
}
