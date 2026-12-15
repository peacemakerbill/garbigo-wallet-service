package com.garbigo.wallet.util;

import jakarta.activation.DataHandler;
import jakarta.mail.Multipart;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimePart;
import jakarta.mail.util.ByteArrayDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.MimeMessageHelper;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts the Garbigo logo, header banners and icons in an email.
 *
 * Templates point at images with a content id, for example {@code <img src="cid:garbigo-header-success">}. This class
 * reads the finished HTML, finds every {@code cid:} reference and does one of two things.
 *
 * <p><b>Linked (recommended).</b> When {@code EMAIL_ASSETS_BASE_URL} is set, every {@code cid:name} in the HTML becomes
 * {@code BASE/name.png} and nothing is attached to the message. Gmail lists any picture that travels inside an email as an
 * attachment chip in the inbox, even an inline one, so linking the pictures is the only way to keep the inbox clean.
 * Upload the pictures once with the upload script that comes with this change.
 *
 * <p><b>Embedded (fallback).</b> With no address set, each picture is added to the message as an inline part with a
 * content id and no file name, so it shows in Gmail, Outlook and Apple Mail without any hosting.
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

    /** Where the pictures are hosted, without a trailing slash. Empty means they are embedded in each email. */
    private static volatile String baseUrl = "";

    private EmailAssets() {
    }

    /** Sets the public address of the pictures. Anything that is not an http or https address switches linking off. */
    public static void useHostedPictures(String address) {
        String clean = address == null ? "" : address.strip().replaceAll("/+$", "");
        if (!clean.isEmpty() && !clean.toLowerCase(Locale.ROOT).matches("^https?://\\S+$")) {
            log.warn("EMAIL: EMAIL_ASSETS_BASE_URL must start with https:// . The pictures will be embedded instead.");
            clean = "";
        }
        baseUrl = clean;
        if (!clean.isEmpty()) {
            log.info("EMAIL: pictures are linked from {}", clean);
        }
    }

    public static void attach(MimeMessageHelper helper, String html) throws MessagingException {
        if (html == null || html.isEmpty()) {
            return;
        }
        String base = baseUrl;
        if (!base.isEmpty()) {
            link(helper.getMimeMessage(), base);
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

    /** Points every {@code cid:name} in the HTML part of the message at the hosted picture. */
    private static void link(Part part, String base) throws MessagingException {
        try {
            Object content = part.getContent();
            if (content instanceof Multipart multipart) {
                for (int i = 0; i < multipart.getCount(); i++) {
                    link(multipart.getBodyPart(i), base);
                }
            } else if (content instanceof String html && part instanceof MimePart mime
                    && part.getDataHandler().getContentType().toLowerCase(Locale.ROOT).startsWith("text/html")) {
                String linked = CID.matcher(html).replaceAll(match -> Matcher.quoteReplacement(base + "/" + match.group(1) + ".png"));
                if (!linked.equals(html)) {
                    mime.setText(linked, "UTF-8", "html");
                }
            }
        } catch (IOException e) {
            throw new MessagingException("Could not link the email pictures", e);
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
