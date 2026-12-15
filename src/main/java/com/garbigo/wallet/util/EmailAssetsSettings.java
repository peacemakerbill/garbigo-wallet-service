package com.garbigo.wallet.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Hands the public address of the email pictures (EMAIL_ASSETS_BASE_URL) to {@link EmailAssets} when the service starts.
 * Leave it empty to embed the pictures in each email instead.
 */
@Component
public class EmailAssetsSettings {

    public EmailAssetsSettings(@Value("${EMAIL_ASSETS_BASE_URL:}") String address) {
        EmailAssets.useHostedPictures(address);
    }
}
