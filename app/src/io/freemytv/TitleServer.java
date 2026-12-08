package io.freemytv;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sends a Netflix series to the end of the shelf from a phone (Home Settings > Netflix series, from afar): a page on
 * port PORT with a form, and the same as a plain POST for a shortcut or curl
 * (`curl -d token=… -d link=… -d name=… http://<TV>:8730/title`). For older people and low vision: someone who helps
 * them puts what they want to watch where they'll find it, without a remote-control app.
 *
 * Only on with a token sent to the TV (`tools/send_key.py <IP> title_token`, Secrets: never in the APK), and only for
 * private addresses (the home network, a VPN's 10/8). It runs in the key service's process, which Fire TV keeps on
 * for the Home button. A wrong token is counted: after MAX_WRONG, nothing is accepted for LOCK_MS. Never logs the token.
 */
final class TitleServer {
    static final int PORT = 8730;
    private static final int MAX_HEAD = 8192, MAX_BODY = 4096, MAX_ANSWERING = 4, MAX_WRONG = 5, MIN_TOKEN = 8;
    private static final long LOCK_MS = 10 * 60_000L;

    private static TitleServer running;

    private final Context app;
    private final ServerSocket server;
    private final AtomicInteger answering = new AtomicInteger();
    private volatile boolean closed;
    private int wrong;
    private long lockedUntil;

    private TitleServer(Context app, ServerSocket server) {
        this.app = app;
        this.server = server;
    }

    /** From the key service: listens when a token was sent, else does nothing. Off the main thread (a file read). */
    static void start(Context c) {
        Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                synchronized (TitleServer.class) {
                    if (running != null || Secrets.get(app, Secrets.TITLE_TOKEN).trim().length() < MIN_TOKEN) return;
                    ServerSocket s = new ServerSocket(PORT, 8);
                    running = new TitleServer(app, s);
                }
                Ui.applyLanguage();   // the page in the TV's language: this process shows nothing else
                AppLog.w("title server on port " + PORT);
                running.serve();
            } catch (IOException | RuntimeException e) {   // nothing may escape: the Home button lives in this process
                AppLog.w("title server: " + e.getMessage());
            }
        }, "TitleServer");
        t.setDaemon(true);
        t.start();
    }

    static void stop() {
        synchronized (TitleServer.class) {
            if (running == null) return;
            running.closed = true;
            try {
                running.server.close();
            } catch (IOException ignored) {
            }
            running = null;
        }
    }

    private void serve() {
        while (!closed) {
            Socket socket;
            try {
                socket = server.accept();
            } catch (IOException e) {
                break;   // closed
            }
            InetAddress from = socket.getInetAddress();
            // The home network and a VPN's private range only: never an address from the internet.
            if (!(from.isSiteLocalAddress() || from.isLoopbackAddress()) || answering.incrementAndGet() > MAX_ANSWERING) {
                if (from.isSiteLocalAddress() || from.isLoopbackAddress()) answering.decrementAndGet();
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
                continue;
            }
            Thread t = new Thread(() -> answer(socket), "TitleServer answer");
            t.setDaemon(true);
            t.start();
        }
    }

    private void answer(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(10_000);
            handle(s.getInputStream(), s.getOutputStream(), System.nanoTime() + 15_000_000_000L);
        } catch (IOException | RuntimeException e) {
            // A phone that went away midway: nothing to do.
        } finally {
            answering.decrementAndGet();
        }
    }

    private void handle(InputStream in, OutputStream out, long deadline) throws IOException {
        String head = readHead(in, deadline);
        if (head == null) return;
        String[] line = head.substring(0, Math.max(0, head.indexOf("\r\n"))).split(" ");
        String method = line.length > 1 ? line[0] : "", target = line.length > 1 ? line[1] : "";
        int query = target.indexOf('?');
        if (query >= 0) target = target.substring(0, query);
        if (!target.equals("/") && !target.equals("/title")) {
            respond(out, "404 Not Found", "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (method.equals("GET") || method.equals("HEAD")) {
            respond(out, "200 OK", "text/html; charset=utf-8", method.equals("HEAD") ? new byte[0] : page(null, false));
            return;
        }
        if (!method.equals("POST")) {
            respond(out, "405 Method Not Allowed", "text/plain; charset=utf-8", new byte[0]);
            return;
        }
        int length = contentLength(head);
        if (length < 0 || length > MAX_BODY) {
            respond(out, "413 Payload Too Large", "text/plain; charset=utf-8", new byte[0]);
            return;
        }
        byte[] body = new byte[length];
        for (int n = 0; n < length; ) {
            int got = in.read(body, n, length - n);
            if (got < 0 || System.nanoTime() > deadline) throw new IOException("cut short");
            n += got;
        }
        String form = new String(body, StandardCharsets.US_ASCII);
        String status = "200 OK", why = null;
        boolean ok = false;
        synchronized (this) {
            long now = SystemClock.elapsedRealtime();
            if (now < lockedUntil) {
                status = "429 Too Many Requests";
                why = Ui.tr("Too many wrong passwords. Try again in a few minutes.");
            } else if (!tokenMatches(field(form, "token"))) {
                status = "403 Forbidden";
                why = Ui.tr("Wrong password.");
                if (++wrong >= MAX_WRONG) {
                    wrong = 0;
                    lockedUntil = now + LOCK_MS;
                    AppLog.w("title server: too many wrong tokens, locked for 10 minutes");
                }
            } else {
                wrong = 0;
                ok = true;
            }
        }
        if (ok) {
            if (!field(form, "remove").isEmpty()) {
                Prefs.setSentTitle(null, null);
            } else {
                String id = NetflixTitles.id(field(form, "link"));
                String name = field(form, "name").trim();
                if (id == null) {
                    ok = false;
                    status = "400 Bad Request";
                    why = Ui.tr("That isn't a Netflix series link or number.");
                } else {
                    Prefs.setSentTitle(id, name.isEmpty() ? "Netflix" : name);
                    NetflixArt.fetch(app, id, name.isEmpty());   // its picture, and its name when none was typed
                }
            }
            if (ok) {
                AppLog.w("title server: the shelf's series changed");
                // The home screen is :home's: tell it, so the card shows now (TitleSent, not exported).
                app.sendBroadcast(new Intent(app, TitleSent.class));
            }
        }
        respond(out, status, "text/html; charset=utf-8", page(why, ok));
    }

    private boolean tokenMatches(String given) {
        String token = Secrets.get(app, Secrets.TITLE_TOKEN).trim();
        if (token.length() < MIN_TOKEN || given == null) return false;
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), given.trim().getBytes(StandardCharsets.UTF_8));
    }

    /** The request line and headers, up to the blank line; null if there are none, too many, or they come too slowly. */
    private static String readHead(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0, b;
        while (matched < 4 && (b = in.read()) >= 0) {
            if (head.size() >= MAX_HEAD || System.nanoTime() > deadline) return null;
            head.write(b);
            matched = (b == '\r' && (matched == 0 || matched == 2)) || (b == '\n' && (matched == 1 || matched == 3)) ? matched + 1
                    : b == '\r' ? 1 : 0;
        }
        return matched == 4 ? head.toString(StandardCharsets.ISO_8859_1.name()) : null;
    }

    private static int contentLength(String head) {
        for (String h : head.split("\r\n")) {
            int colon = h.indexOf(':');
            if (colon > 0 && h.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                try {
                    return Integer.parseInt(h.substring(colon + 1).trim());
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
        }
        return -1;
    }

    /** One field of a form (application/x-www-form-urlencoded), or "". */
    private static String field(String form, String name) {
        for (String pair : form.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) {
                    return "";
                }
            }
        }
        return "";
    }

    private static void respond(OutputStream out, String status, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff"
                + "\r\nX-Frame-Options: DENY\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    /** The form, with what's on the shelf now and how the last request went. */
    private byte[] page(String why, boolean done) {
        String[] sent = Prefs.sentTitle();
        StringBuilder b = new StringBuilder(2048).append("<!doctype html><html lang=\"").append(esc(Ui.language))
                .append("\"><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
                .append("<title>Free My TV</title><style>")
                .append("body{margin:0 auto;max-width:34em;padding:24px;font:17px/1.5 system-ui,-apple-system,sans-serif;")
                .append("background:#1c1c1e;color:#f5f5f7}h1{font-size:24px}label{display:block;margin-top:14px}")
                .append("input{box-sizing:border-box;width:100%;font:17px system-ui,sans-serif;padding:12px;border-radius:10px;border:0;margin-top:4px}")
                .append("button{display:block;box-sizing:border-box;width:100%;margin:16px 0 0;padding:14px;border:0;")
                .append("border-radius:12px;background:#e50914;color:#fff;font:600 17px system-ui,sans-serif}")
                .append("button.r{background:#3a3a3c}.s{color:#98989d;font-size:15px}.ok{color:#7ee08a;font-size:20px}")
                .append(".no{color:#ffc266;font-size:20px}</style><h1>").append(esc(Ui.tr("Netflix series"))).append(" · Free My TV</h1>");
        if (done) b.append("<p class=ok>").append(esc(Ui.tr("Done: it's on the TV's shelf."))).append("</p>");
        if (why != null) b.append("<p class=no>").append(esc(why)).append("</p>");
        b.append("<p class=s>").append(esc(sent != null ? Ui.trf("On the shelf now: {name}", "name", sent[1])
                : Ui.tr("No series on the shelf now."))).append("</p>")
                .append("<form method=post action=\"/title\"><label>").append(esc(Ui.tr("Link or number of the series")))
                .append("<input name=link inputmode=url autocomplete=off autocapitalize=off autocorrect=off spellcheck=false placeholder=\"https://www.netflix.com/title/…\"></label><label>")
                .append(esc(Ui.tr("Name on the card"))).append("<input name=name autocomplete=off></label><label>")
                .append(esc(Ui.tr("Password"))).append("<input name=token type=password autocomplete=current-password required></label>")
                .append("<button>").append(esc(Ui.tr("Send to the TV"))).append("</button>")
                .append("<button class=r name=remove value=1 formnovalidate>").append(esc(Ui.tr("Remove from the shelf")))
                .append("</button></form></html>");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(ch);
            }
        }
        return b.toString();
    }
}
