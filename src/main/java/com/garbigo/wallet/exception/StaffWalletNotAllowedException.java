package com.garbigo.wallet.exception;

/**
 * Thrown when a staff account (admin or finance) tries to open a wallet. Staff handle company money through the
 * finance tools and never hold a personal balance, which removes a route for fraud.
 */
@SuppressWarnings("serial")
public class StaffWalletNotAllowedException extends RuntimeException {
    public StaffWalletNotAllowedException(String message) {
        super(message);
    }
}
