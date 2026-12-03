package com.garbigo.wallet.exception;

public class PhoneNumberUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PhoneNumberUnavailableException(String message) {
        super(message);
    }
}