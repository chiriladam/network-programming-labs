import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Iterator;
import java.util.stream.Stream;

/**
 * Part 1: a subscriber. Shows every new message of one topic, as it arrives:
 *
 *   java -cp out Subscriber <broker> <topic>
 *   [grades] teacher: Lab 3 grades are online   (#17)
 *
 * GET /topics/<topic>/stream is an answer that never ends: the broker writes one
 * JSON message per line into it. If the connection breaks (the broker restarts),
 * the subscriber connects again with ?after=<last id>, so it misses nothing.
 */
public final class Subscriber {

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                StandardCharsets.UTF_8));                    // letters like ă, î, ș on every console
        if (args.length < 2) {
            System.out.println("Usage: java -cp out Subscriber <broker host:port> <topic>");
            return;
        }
        String broker = Publisher.baseUrl(args[0]);
        String topic = args[1];
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        long lastId = -1;                                    // -1: only the new messages

        while (true) {
            String url = broker + "/topics/" + topic + "/stream" + (lastId >= 0 ? "?after=" + lastId : "");
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(url)).GET().build();
                HttpResponse<Stream<String>> r = http.send(req, HttpResponse.BodyHandlers.ofLines());
                if (r.statusCode() != 200) {
                    System.out.println("! " + r.statusCode() + ": " + String.join(" ", r.body().toList()));
                    return;                                  // e.g. a bad topic name: retrying will not help
                }
                long start = r.headers().firstValueAsLong("X-Last-Id").orElse(0);
                if (lastId < 0) lastId = start;              // the first time: everything after this is new
                System.out.println("* Subscribed to " + topic + " at " + broker
                        + " (from id " + (lastId + 1) + "). Waiting for messages...");
                Iterator<String> lines = r.body().iterator();
                while (lines.hasNext()) {                    // blocks until the broker writes the next line
                    String line = lines.next();
                    if (line.isBlank()) continue;            // heartbeat
                    Message m = Message.fromJson(line);
                    if (m.id() <= lastId) continue;          // already shown
                    lastId = m.id();
                    System.out.println("[" + m.topic() + "] " + m.sender() + ": " + clean(m.body()) + "   (#" + m.id() + ")");
                }
                System.out.println("* The broker closed the stream.");
            } catch (java.io.IOException | UncheckedIOException e) {
                System.out.println("* No connection to the broker (" + e.getClass().getSimpleName() + ").");
            }
            System.out.println("* Connecting again in 3 s...");
            Thread.sleep(3000);
        }
    }

    /** Control characters could mess up the console. */
    static String clean(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(Character.isISOControl(c) ? '?' : c);
        return sb.toString();
    }
}
