package io.freemytv;

import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The picture of the Netflix series sent to the shelf (Home Settings > Netflix series): the one Netflix's public page
 * for the title shares (og:image, 1280×720), and its name when none was typed. Only netflix.com's page (redirects
 * followed by hand, only within www.netflix.com), only its first 64 KB, and the picture through NetPicture (https, no
 * home-network host, image/*, 4 MB, 10 s). Nothing is sent but the title's number. A fork's addition: the project
 * talks to Netflix nowhere else.
 */
final class NetflixArt {
    private NetflixArt() {}

    private static final int MAX_PAGE = 64 << 10, MAX_REDIRECTS = 3, TIMEOUT_MS = 8000;
    private static final Pattern META = Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT = Pattern.compile("content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);

    /** The picture's file beside the sent series (Prefs.sentTitle); gone when the series changes. */
    static File file(Context c) {
        return new File(c.getFilesDir(), "sent-title.jpg");
    }

    /** After a series was sent: fetches its picture (and its name, with `wantName`) off the calling thread. */
    static void fetch(Context c, String id, boolean wantName) {
        Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                String html = page(id);
                String picture = meta(html, "og:image"), name = wantName ? name(meta(html, "og:title")) : null;
                byte[] jpg = picture != null && trusted(picture) ? NetPicture.get(picture) : null;
                String[] now = Prefs.sentTitle();
                if (now == null || !now[0].equals(id)) return;   // another series came meanwhile
                if (jpg != null) save(app, jpg);
                if (name != null && !name.isEmpty()) Prefs.setSentTitle(id, name, false);
                AppLog.w("sent title: " + (jpg != null ? "picture" : "no picture") + (name != null ? ", name" : ""));
                app.sendBroadcast(new Intent(app, TitleSent.class));   // the home screen shows it now
            } catch (IOException | RuntimeException e) {   // no picture: the red card stays. Nothing may escape this thread.
                AppLog.w("sent title: no picture: " + e.getClass().getSimpleName());
            }
        }, "NetflixArt");
        t.setDaemon(true);
        t.start();
    }

    private static void save(Context c, byte[] jpg) throws IOException {
        File done = file(c), part = new File(c.getFilesDir(), "sent-title.jpg.tmp");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(jpg);
        }
        if (!part.renameTo(done)) throw new IOException("not saved");
    }

    /** The head of netflix.com's page for the title (its share tags are in the first few KB). */
    private static String page(String id) throws IOException {
        String at = NetflixTitles.uri(id);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL url = new URL(at);
            if (!"https".equals(url.getProtocol()) || !"www.netflix.com".equalsIgnoreCase(url.getHost())) throw new IOException("not netflix.com");
            HttpURLConnection http = (HttpURLConnection) url.openConnection();
            try {
                http.setInstanceFollowRedirects(false);
                http.setUseCaches(false);
                http.setConnectTimeout(TIMEOUT_MS);
                http.setReadTimeout(TIMEOUT_MS);
                http.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36");
                http.setRequestProperty("Accept-Language", Ui.locale().toLanguageTag());
                int code = http.getResponseCode();
                if (code >= 300 && code < 400) {
                    String next = http.getHeaderField("Location");
                    if (next == null) throw new IOException("redirect without a place");
                    at = new URL(url, next).toString();
                    continue;
                }
                if (code != 200) throw new IOException("HTTP " + code);
                try (InputStream in = http.getInputStream()) {
                    byte[] head = new byte[MAX_PAGE];
                    int n = 0;
                    for (int got; n < head.length && (got = in.read(head, n, head.length - n)) > 0; ) n += got;
                    return new String(head, 0, n, StandardCharsets.UTF_8);
                }
            } finally {
                http.disconnect();
            }
        }
        throw new IOException("too many redirects");
    }

    /** A share tag's content (`og:image`, `og:title`), its entities undone, or null. */
    static String meta(String html, String property) {
        Matcher m = META.matcher(html);
        while (m.find()) {
            String tag = m.group();
            if (!tag.contains("\"" + property + "\"")) continue;
            Matcher c = CONTENT.matcher(tag);
            if (c.find()) return c.group(1).replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
                    .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        }
        return null;
    }

    /** Netflix's own picture hosts only. */
    static boolean trusted(String address) {
        try {
            URL u = new URL(address);
            String host = u.getHost().toLowerCase(Locale.ROOT);
            return "https".equals(u.getProtocol()) && (host.endsWith(".nflxso.net") || host.endsWith(".nflximg.net"));
        } catch (IOException e) {
            return false;
        }
    }

    /** "Ve Stranger Things | Sitio oficial de Netflix" → "Stranger Things" (the page's own words around the name). */
    static String name(String title) {
        if (title == null) return null;
        String t = title;
        int bar = t.lastIndexOf(" | ");
        if (bar > 0) t = t.substring(0, bar);
        for (String lead : new String[] {"Watch ", "Ve ", "Mira ", "Assistir ", "Assista ", "Regarder ", "Guarda ", "Kijk "}) {
            if (t.startsWith(lead)) {
                t = t.substring(lead.length());
                break;
            }
        }
        return t.trim();
    }
}
