import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Part 1: a publisher. Publishes every line that the user types to one topic.
 *
 *   java -cp out Publisher <broker> <topic> <name> [token]
 *   java -cp out Publisher 192.168.1.5:8080 grades teacher teacher-7Hq2xP9c
 *
 * Typed:  a line of text -> POST /topics/<topic>/messages
 *         /topics        -> GET /topics
 *         /quit          -> stop
 */
public final class Publisher {

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                StandardCharsets.UTF_8));                    // letters like ă, î, ș on every console
        if (args.length < 3) {
            System.out.println("Usage: java -cp out Publisher <broker host:port> <topic> <name> [token]");
            return;
        }
        String broker = baseUrl(args[0]);
        String topic = args[1];
        String name = args[2];
        String token = args.length > 3 ? args[3] : null;
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        System.out.println("Publishing to " + broker + "/topics/" + topic + " as " + name
                + (token == null ? " (no token)" : "") + ". Type a message and Enter; /topics; /quit");
        BufferedReader keyboard = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while (true) {
            System.out.print("> ");
            System.out.flush();
            if ((line = keyboard.readLine()) == null || line.strip().equals("/quit")) break;
            line = line.strip();
            if (line.isEmpty()) continue;
            try {
                if (line.equals("/topics")) {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(broker + "/topics")).GET().build();
                    HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
                    System.out.println("  " + r.statusCode() + " " + r.body());
                } else {
                    publish(http, broker, topic, name, token, line);
                }
            } catch (IOException e) {
                System.out.println("  ! cannot reach the broker at " + broker + ": " + e);
            }
        }
    }

    private static void publish(HttpClient http, String broker, String topic, String name, String token, String text)
            throws IOException, InterruptedException {
        String json = "{\"sender\":" + Json.quote(name) + ",\"body\":" + Json.quote(text) + "}";
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(broker + "/topics/" + topic + "/messages"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (token != null) b.header("Authorization", "Bearer " + token);
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (r.statusCode() == 202) {
            Message m = Message.fromJson(r.body());
            System.out.println("  202 Accepted: id " + m.id() + " in " + m.topic() + ", " + m.time());
        } else {
            String why = r.body();
            try {
                Map<String, Object> o = Json.parseObject(r.body());
                if (o.get("error") instanceof String s) why = s;
            } catch (IllegalArgumentException ignored) {
            }
            System.out.println("  " + r.statusCode() + " " + reason(r.statusCode()) + ": " + why);
        }
    }

    static String reason(int code) {
        return switch (code) {
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 413 -> "Content Too Large";
            default -> "";
        };
    }

    /** "192.168.1.5:8080" -> "http://192.168.1.5:8080" */
    static String baseUrl(String s) {
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
