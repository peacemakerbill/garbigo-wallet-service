package com.garbigo.wallet.util;

import jakarta.activation.DataHandler;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.util.ByteArrayDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Embeds the Garbigo logo, header banners and icons in an email.
 *
 * Templates point at images with a content id, for example {@code <img src="cid:garbigo-header-success">}. This class
 * reads the finished HTML, finds every {@code cid:} reference and adds the matching file from
 * {@code src/main/resources/email-assets/} to the message as an inline image. The pictures travel inside the message, so
 * they show in Gmail, Outlook and Apple Mail without any image hosting.
 *
 * Each picture is added as an inline part with a content id and no file name. Spring's own {@code addInline} gives every
 * part the file name "inline", and Gmail lists any part that has a file name as an attachment, so the inbox showed a
 * paperclip chip called "inline" under the subject. A part without a file name is only ever drawn where the HTML points at
 * it.
 *
 * Call {@link #attach} after {@code helper.setText(...)}. The helper must be multipart, which
 * {@code new MimeMessageHelper(message, true, "UTF-8")} is.
 */
public final class EmailAssets {

    private static final Logger log = LoggerFactory.getLogger(EmailAssets.class);
    private static final Pattern CID = Pattern.compile("cid:([a-z0-9-]+)");
    private static final String[][] TYPES = {{"png", "image/png"}, {"gif", "image/gif"}};

    /** The pictures are small and never change while the service runs, so each is read from the jar once. */
    private static final Map<String, byte[]> CACHE = new ConcurrentHashMap<>();
    private static final Set<String> MISSING = ConcurrentHashMap.newKeySet();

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
                byte[] bytes = bytes(name, type[0]);
                if (bytes != null) {
                    inline(helper, name, bytes, type[1]);
                    break;
                }
            }
        }
    }

    /** Adds one picture the way mail clients expect an embedded image: inline, with a content id, and no file name. */
    static void inline(MimeMessageHelper helper, String contentId, byte[] bytes, String mime) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(bytes, mime)));
        part.setContentID("<" + contentId + ">");
        part.setDisposition(MimeBodyPart.INLINE);
        part.setHeader("Content-Transfer-Encoding", "base64");
        helper.getMimeMultipart().addBodyPart(part);
    }

    private static byte[] bytes(String name, String extension) {
        String key = name + "." + extension;
        byte[] cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        ClassPathResource resource = new ClassPathResource("email-assets/" + key);
        if (!resource.exists()) {
            return null;
        }
        try (InputStream in = resource.getInputStream()) {
            byte[] read = in.readAllBytes();
            CACHE.put(key, read);
            return read;
        } catch (IOException e) {
            if (MISSING.add(key)) {
                log.warn("EMAIL: could not read the picture {}: {}", key, e.getMessage());
            }
            return null;
        }
    }

    /** Builds a multipart helper for the message, the shape {@link #attach} needs. */
    public static MimeMessageHelper helper(MimeMessage message) throws MessagingException {
        return new MimeMessageHelper(message, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED, "UTF-8");
    }
}
