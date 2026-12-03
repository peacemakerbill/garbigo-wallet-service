package com.garbigo.wallet.exception;

/**
 * Thrown when attempting to freeze a wallet that is already frozen —
 * prevents a silent no-op from being reported back as a fresh success.
 */
public class WalletAlreadyFrozenException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WalletAlreadyFrozenException(String message) {
        super(message);
    }
}