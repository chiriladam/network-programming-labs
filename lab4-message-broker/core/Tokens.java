import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Task 3: the publishers that the broker knows, read from a file (tokens.txt):
 *
 *   # token              publisher   topics it may publish to (* = all)
 *   teacher-7Hq2xP9c     teacher     grades,news
 *
 * Only publishing needs a token; subscribing does not.
 */
public final class Tokens {

    /** One line of the file. */
    public record Entry(String name, Set<String> topics) {
        public boolean mayPublishTo(String topic) {
            return topics.contains("*") || topics.contains(topic);
        }
    }

    /** What the broker decides about a publish. */
    public enum Check { OK, UNAUTHENTICATED, FORBIDDEN }

    private final Map<String, Entry> byToken = new HashMap<>();   // only read after the start

    public Tokens(Path file) throws IOException {
        int n = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\\s+");
            if (f.length != 3) throw new IOException("bad line in " + file + ": " + line);
            byToken.put(f[0], new Entry(f[1], Set.copyOf(java.util.Arrays.asList(f[2].split(",")))));
            n++;
        }
        if (n == 0) throw new IOException("no tokens in " + file);
    }

    public int size() {
        return byToken.size();
    }

    /** The publisher of a token, or null if the token is missing or unknown. */
    public Entry find(String token) {
        return token == null ? null : byToken.get(token);
    }

    /**
     * UNAUTHENTICATED: no token or an unknown one (HTTP 401 / gRPC Unauthenticated).
     * FORBIDDEN: a known token, but not for this topic or not for this sender name (HTTP 403 / PermissionDenied).
     */
    public Check check(String token, String topic, String sender) {
        Entry p = find(token);
        if (p == null) return Check.UNAUTHENTICATED;
        if (!p.mayPublishTo(topic) || !p.name().equals(sender)) return Check.FORBIDDEN;
        return Check.OK;
    }

    /** The token from "Bearer <token>", or null. */
    public static String fromBearer(String header) {
        if (header == null) return null;
        header = header.strip();
        if (header.length() < 7 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return null;
        String t = header.substring(7).strip();
        return t.isEmpty() ? null : t;
    }
}
