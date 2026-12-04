package com.garbigo.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** A phone number whose registered name the person wants to see before using it. */
@Data
public class PhoneOwnerRequest {

    /** Accepts 07XXXXXXXX, 01XXXXXXXX, 254XXXXXXXXX or +254XXXXXXXXX. Spaces are ignored. */
    @NotBlank
    @Pattern(
            regexp = "^\\+?[0-9 ]{9,15}$",
            message = "Enter a valid M-Pesa number such as 07XXXXXXXX or 2547XXXXXXXX"
    )
    private String phoneNumber;

    /**
     * Optional. The name the person expects the number to be registered to, for example their own account name or the
     * name of a payee. When given, the answer says whether that name fits what Safaricom returned.
     */
    @Size(max = 120, message = "Keep the expected name under 120 characters")
    private String expectedName;
}
