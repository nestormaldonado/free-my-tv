package io.freemytv;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Netflix series sent to the end of the shelf (Home Settings > Netflix series): its title number from what was typed,
 * a bare number or the address of its page (netflix.com/title/…, /watch/…, ?jbv=…, a country's /es/title/… too).
 */
final class NetflixTitles {
    private NetflixTitles() {}

    private static final Pattern IN_ADDRESS = Pattern.compile("(?:/title/|/watch/|[?&]jbv=)(\\d{5,12})");
    private static final Pattern BARE = Pattern.compile("\\d{5,12}");

    /** The title number, or null when the text names none. */
    static String id(String typed) {
        if (typed == null) return null;
        String t = typed.trim();
        if (BARE.matcher(t).matches()) return t;
        if (!t.toLowerCase(java.util.Locale.ROOT).contains("netflix.")) return null;
        Matcher m = IN_ADDRESS.matcher(t);
        return m.find() ? m.group(1) : null;
    }

    /** The page Netflix's TV app opens the title at (HomeApps.open names its activity and the source). */
    static String uri(String id) {
        return "https://www.netflix.com/title/" + id;
    }
}
