package com.garbigo.wallet.exception;

/**
 * Thrown when attempting to unfreeze a wallet that isn't currently
 * frozen — prevents a silent no-op from being reported back as a fresh
 * success.
 */
public class WalletNotFrozenException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WalletNotFrozenException(String message) {
        super(message);
    }
}