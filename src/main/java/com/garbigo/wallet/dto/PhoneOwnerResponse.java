package com.garbigo.wallet.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * The name registered on a phone number. Safaricom hides most of the middle and last names (for example "John M****** M******"),
 * and that is passed on as it comes, so nothing more than Safaricom allows is ever shown.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PhoneOwnerResponse {
    private boolean found;
    /** The number as it was checked, in 254XXXXXXXXX form. */
    private String phoneNumber;
    private String firstName;
    private String middleName;
    private String lastName;
    /** The three names joined, ready to show. */
    private String displayName;
    /** A sentence for the person: what was found, or why nothing was. */
    private String message;
    /** MATCH or NO_MATCH when an expected name was sent and a name was found, otherwise null. */
    private String nameMatch;
    /** True when this answer came from the short lived store instead of a fresh call to Safaricom. */
    private boolean fromStore;

    public PhoneOwnerResponse(boolean found, String phoneNumber, String firstName, String middleName, String lastName,
                              String displayName, String message) {
        this(found, phoneNumber, firstName, middleName, lastName, displayName, message, null, false);
    }

    /** A copy for one caller, with the comparison against the name that caller expects. */
    public PhoneOwnerResponse forCaller(String nameMatch, boolean fromStore) {
        return new PhoneOwnerResponse(found, phoneNumber, firstName, middleName, lastName, displayName, message,
                nameMatch, fromStore);
    }
}
