package com.garbigo.wallet.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hosts the email pictures on Cloudinary by itself, so emails can link them instead of carrying them.
 *
 * <p>Gmail shows an attachment chip under the subject for any picture that travels inside an email, even an inline one.
 * Linking the pictures avoids that. When the service starts, and Cloudinary is set (cloudinary.cloud-name, which application.yml fills from CLOUDINARY_CLOUD_NAME), this class
 * checks each picture and does the rest in the background:
 * <ul>
 *   <li>The address of a picture contains a short fingerprint of its bytes, for example
 *       {@code garbigo/shared/email/garbigo-mark-1a2b3c4d.png}. The same picture always has the same address, and a changed
 *       picture gets a new one, so nothing is ever stale and nothing is ever uploaded twice.</li>
 *   <li>If the address already answers, the picture is hosted and nothing is sent. That is the normal case on every
 *       start after the first, and on every other platform or service that shares the account.</li>
 *   <li>If it does not answer and cloudinary.api-key and cloudinary.api-secret are set, the picture is uploaded. Uploading
 *       does not overwrite, so two services starting at the same moment cannot create a duplicate.</li>
 *   <li>A service that only has the cloud name links the pictures as soon as another service has uploaded them.</li>
 * </ul>
 * Until a picture is confirmed hosted, emails embed it, so a missing or unreachable Cloudinary never breaks an email.
 * Missing pictures are checked again every minute for the first five minutes, then every ten minutes.
 */
@Component
public class EmailPictureHost {

    private static final Logger log = LoggerFactory.getLogger(EmailPictureHost.class);
    /** Everything Garbigo keeps on Cloudinary lives under one folder, with a subfolder for each group of things. */
    private static final String ROOT = "garbigo";
    /** The email pictures are the same for every service, so they are stored once, in a shared folder. */
    private static final String EMAIL_FOLDER = ROOT + "/shared/email";
    /** The folders created when this service can upload, so the layout is there before anything is stored in it. */
    private static final List<String> FOLDERS = List.of(ROOT, ROOT + "/shared", EMAIL_FOLDER,
            ROOT + "/auth", ROOT + "/auth/profile-pictures", ROOT + "/auth/cover-photos",
            ROOT + "/collection", ROOT + "/wallet", ROOT + "/messenger", ROOT + "/c2b", ROOT + "/ai");
    private static final Pattern CLOUD = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int QUICK_RETRIES = 5;

    /** The two addresses are fixed. They can be changed with system properties, which is how the tests reach a local server. */
    private static final String CDN = System.getProperty("garbigo.cloudinary.cdn", "https://res.cloudinary.com");
    private static final String API = System.getProperty("garbigo.cloudinary.api", "https://api.cloudinary.com/v1_1");

    /** Picture name to its hosted address. A picture is only in here once it is confirmed to be there. */
    private static final Map<String, String> HOSTED = new ConcurrentHashMap<>();

    private final String cloud;
    private final String key;
    private final String secret;
    /** What this service found already there and what it uploaded itself, for the summary in the log. */
    private final AtomicInteger already = new AtomicInteger();
    private final AtomicInteger uploaded = new AtomicInteger();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    record Picture(String name, String extension, byte[] bytes, String fingerprint) {
        static Picture of(String name, String extension, byte[] bytes) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
                return new Picture(name, extension, bytes, HexFormat.of().formatHex(digest, 0, 4));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        String publicId() {
            return EMAIL_FOLDER + "/" + name + "-" + fingerprint;
        }
    }

    public EmailPictureHost(@Value("${cloudinary.cloud-name:}") String cloud,
                            @Value("${cloudinary.api-key:}") String key,
                            @Value("${cloudinary.api-secret:}") String secret) {
        this.cloud = cloud == null ? "" : cloud.strip();
        this.key = key == null ? "" : key.strip();
        this.secret = secret == null ? "" : secret.strip();
    }

    /** The hosted address of a picture, or null when it is not hosted yet and has to be embedded. */
    public static String url(String name) {
        return HOSTED.get(name);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (cloud.isEmpty()) {
            log.info("EMAIL: pictures are embedded in each email. Set CLOUDINARY_CLOUD_NAME to link them from Cloudinary instead, which keeps Gmail from showing an attachment chip.");
            return;
        }
        if (!CLOUD.matcher(cloud).matches()) {
            log.warn("EMAIL: CLOUDINARY_CLOUD_NAME is not a valid cloud name. The pictures will be embedded.");
            return;
        }
        Thread worker = new Thread(this::run, "email-pictures");
        worker.setDaemon(true);
        worker.start();
    }

    /** Runs until every picture is hosted, looking again after a minute at first and later every ten minutes. */
    void run() {
        if (canUpload()) {
            ensureFolders();
        }
        List<Picture> pictures = discover();
        if (pictures.isEmpty()) {
            return;
        }
        boolean first = true;
        int round = 0;
        while (true) {
            int missing = check(pictures);
            if (first || missing == 0) {
                log.info("EMAIL: {} pictures checked: {} already on Cloudinary, {} uploaded now, {} waiting{}", pictures.size(), already.get(),
                        uploaded.get(), missing, missing == 0 ? ", every picture is linked from Cloudinary"
                                : canUpload() ? ", they stay embedded in emails until they are uploaded"
                                : ", they stay embedded in emails until a service with CLOUDINARY_API_KEY and CLOUDINARY_API_SECRET uploads them");
                first = false;
            }
            if (missing == 0) {
                return;
            }
            try {
                Thread.sleep(Duration.ofMinutes(round++ < QUICK_RETRIES ? 1 : 10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** One pass over the pictures that are not hosted yet. Returns how many still are not. */
    int check(List<Picture> pictures) {
        int missing = 0;
        for (Picture p : pictures) {
            if (HOSTED.containsKey(p.name())) {
                continue;
            }
            String url = CDN + "/" + cloud + "/image/upload/" + p.publicId() + "." + p.extension();
            try {
                if (exists(url)) {
                    already.incrementAndGet();
                    HOSTED.put(p.name(), url);
                    continue;
                }
                if (canUpload() && upload(p)) {
                    uploaded.incrementAndGet();
                    HOSTED.put(p.name(), url);
                    continue;
                }
            } catch (IOException e) {
                log.warn("EMAIL: could not reach Cloudinary for {}: {}", p.name(), e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return missing + 1;
            }
            missing++;
        }
        return missing;
    }

    private boolean canUpload() {
        return !key.isEmpty() && !secret.isEmpty();
    }

    private boolean exists(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).method("HEAD", HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(10)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
    }

    /**
     * Creates the Garbigo folders on Cloudinary, so the layout is there before anything is stored in it. Safe to repeat.
     * Returns how many folders Cloudinary confirmed.
     */
    int ensureFolders() {
        int done = 0;
        String login = Base64.getEncoder().encodeToString((key + ":" + secret).getBytes(StandardCharsets.UTF_8));
        for (String folder : FOLDERS) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(API + "/" + cloud + "/folders/" + folder))
                        .header("Authorization", "Basic " + login)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .timeout(Duration.ofSeconds(15)).build();
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status >= 200 && status < 300) {
                    done++;
                }
            } catch (IOException e) {
                log.warn("EMAIL: could not reach Cloudinary to create its folders: {}", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                return done;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return done;
            }
        }
        return done;
    }

    /**
     * Signed upload into the shared email folder. overwrite=false hands back the existing picture when another service got
     * there first. Accounts in the newer dynamic folder mode show the folder through asset_folder, so it is sent too, and
     * an account that refuses that parameter gets the same upload without it (the folder is still in the picture's id).
     */
    private boolean upload(Picture p) throws IOException, InterruptedException {
        HttpResponse<String> response = send(p, true);
        if (response.statusCode() == 400) {
            response = send(p, false);
        }
        if (response.statusCode() == 200) {
            log.info("EMAIL: uploaded the picture {} to Cloudinary", p.name());
            return true;
        }
        Matcher message = Pattern.compile("\"message\"\\s*:\\s*\"([^\"]*)\"").matcher(response.body());
        log.warn("EMAIL: Cloudinary refused the picture {} (HTTP {}): {}", p.name(), response.statusCode(), message.find() ? message.group(1) : "no message");
        return false;
    }

    private HttpResponse<String> send(Picture p, boolean withAssetFolder) throws IOException, InterruptedException {
        String stamp = String.valueOf(System.currentTimeMillis() / 1000);
        // Cloudinary signs every field except the file, the key and the signature itself, sorted by name.
        String toSign = (withAssetFolder ? "asset_folder=" + EMAIL_FOLDER + "&" : "")
                + "overwrite=false&public_id=" + p.publicId() + "&timestamp=" + stamp + "&unique_filename=false";
        String boundary = "----garbigo" + UUID.randomUUID().toString().replace("-", "");
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        field(body, boundary, "api_key", key);
        field(body, boundary, "timestamp", stamp);
        field(body, boundary, "signature", sha1(toSign + secret));
        field(body, boundary, "public_id", p.publicId());
        if (withAssetFolder) {
            field(body, boundary, "asset_folder", EMAIL_FOLDER);
        }
        field(body, boundary, "overwrite", "false");
        field(body, boundary, "unique_filename", "false");
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + p.name() + "." + p.extension()
                + "\"\r\nContent-Type: image/" + p.extension() + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(p.bytes());
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(API + "/" + cloud + "/image/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .timeout(Duration.ofSeconds(30)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void field(java.io.ByteArrayOutputStream out, String boundary, String name, String value) throws IOException {
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String sha1(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every picture the email templates can point at: the files in src/main/resources/email-assets. */
    List<Picture> discover() {
        List<Picture> found = new ArrayList<>();
        try {
            for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath*:email-assets/*")) {
                String file = resource.getFilename();
                if (file == null) {
                    continue;
                }
                String lower = file.toLowerCase(java.util.Locale.ROOT);
                int dot = file.lastIndexOf('.');
                if (dot < 1 || !(lower.endsWith(".png") || lower.endsWith(".gif"))) {
                    continue;
                }
                try (java.io.InputStream in = resource.getInputStream()) {
                    found.add(Picture.of(file.substring(0, dot), lower.substring(dot + 1), in.readAllBytes()));
                }
            }
        } catch (IOException e) {
            log.warn("EMAIL: could not list the email pictures: {}", e.getMessage());
        }
        return found;
    }
}
