package com.garbigo.wallet.util;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Embeds the Garbigo logo, header banners and icons in an email.
 *
 * Templates point at images with a content id, for example {@code <img src="cid:garbigo-header-success">}. This class
 * reads the finished HTML, finds every {@code cid:} reference and attaches the matching file from
 * {@code src/main/resources/email-assets/} as an inline image. The pictures travel inside the message, so they show in
 * Gmail, Outlook and Apple Mail without any image hosting and without a "show images" prompt.
 *
 * Call {@link #attach} after {@code helper.setText(...)}. The helper must be multipart, which
 * {@code new MimeMessageHelper(message, true, "UTF-8")} is.
 */
public final class EmailAssets {

    private static final Pattern CID = Pattern.compile("cid:([a-z0-9-]+)");
    private static final String[][] TYPES = {{"png", "image/png"}, {"gif", "image/gif"}};

    private EmailAssets() {
    }

    public static void attach(MimeMessageHelper helper, String html) throws MessagingException {
        if (html == null || html.isEmpty()) {
            return;
        }
        Set<String> done = new HashSet<>();
        Matcher matcher = CID.matcher(html);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!done.add(name)) {
                continue;
            }
            for (String[] type : TYPES) {
                ClassPathResource resource = new ClassPathResource("email-assets/" + name + "." + type[0]);
                if (resource.exists()) {
                    helper.addInline(name, resource, type[1]);
                    break;
                }
            }
        }
    }

    /** Builds a multipart helper for the message, the shape {@link #attach} needs. */
    public static MimeMessageHelper helper(MimeMessage message) throws MessagingException {
        return new MimeMessageHelper(message, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED, "UTF-8");
    }
}
