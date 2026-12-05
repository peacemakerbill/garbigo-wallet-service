package com.garbigo.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
public class UpdatePreferredCurrencyRequest {

    /**
     * 3-letter currency code, such as USD or KES. Upper or lower case is
     * accepted and saved upper case. A code with no exchange rate is
     * refused by WalletService.updatePreferredCurrency.
     */
    @NotBlank
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "Pick a 3-letter currency code such as USD or KES")
    private String currency;
}
