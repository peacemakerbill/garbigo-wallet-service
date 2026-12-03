package com.garbigo.wallet.exception;

/**
 * Thrown when attempting to create a wallet for an account (email) or
 * userId that already has one. Callers should GET /wallet instead of
 * re-POSTing /wallet/create.
 */
public class WalletAlreadyExistsException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WalletAlreadyExistsException(String message) {
        super(message);
    }
}