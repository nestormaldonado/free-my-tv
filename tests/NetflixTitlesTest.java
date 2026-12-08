package io.freemytv;

/** What NetflixTitles.id reads from a typed number or a page's address. Run by tools/test-shelf.sh. */
public final class NetflixTitlesTest {
    private static int failures;

    private static void check(String typed, String want) {
        String got = NetflixTitles.id(typed);
        if (want == null ? got != null : !want.equals(got)) {
            failures++;
            System.out.println("FAIL: " + typed + " -> " + got + ", want " + want);
        }
    }

    public static void main(String[] args) {
        check("80057281", "80057281");
        check("  80057281 ", "80057281");
        check("https://www.netflix.com/title/80057281", "80057281");
        check("netflix.com/es/title/80057281?s=a&trkid=1", "80057281");
        check("https://www.netflix.com/watch/80077368?trackId=1", "80077368");
        check("https://www.netflix.com/browse?jbv=80057281", "80057281");
        check("https://www.netflix.com/es-en/title/70305903", "70305903");
        check("https://example.com/title/80057281", null);   // not Netflix's
        check("Stranger Things", null);
        check("123", null);
        check("", null);
        check(null, null);
        if (failures > 0) System.exit(1);
        System.out.println("NetflixTitlesTest: all passed");
    }
}
