import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Part 1: the broker over HTTP, on the HTTP server of the JDK (com.sun.net.httpserver).
 *
 *   java -cp out HttpBroker [port] [--data <dir>] [--tokens <file>]
 *
 *   POST /topics/{topic}/messages   queues a message                 202 Accepted + the message
 *   GET  /topics/{topic}/stream     new messages, as they arrive     200 OK, an answer that stays open:
 *                                   one JSON message per line (application/x-ndjson)
 *        ?after=N                   first the stored messages with id > N (used by a subscriber that reconnects)
 *   GET  /topics                    the topics, and their sizes      200 OK
 *
 * Every request runs on its own thread (a cached thread pool), so many
 * clients are served at the same time; the data they share is in Hub.
 */
public final class HttpBroker {

    static final int MAX_REQUEST = 64 * 1024;                // bytes of a request body
    static final long HEARTBEAT_MS = 15_000;                 // an empty line to a quiet subscriber

    private final Hub hub;
    private final Tokens tokens;
    private final BrokerLog log;

    HttpBroker(Hub hub, Tokens tokens, BrokerLog log) {
        this.hub = hub;
        this.tokens = tokens;
        this.log = log;
    }

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                StandardCharsets.UTF_8));                    // letters like ă, î, ș on every console
        int port = 8080;
        String data = "data";
        String tokensFile = "tokens.txt";
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--data") && i + 1 < args.length) data = args[++i];
            else if (args[i].equals("--tokens") && i + 1 < args.length) tokensFile = args[++i];
            else port = Integer.parseInt(args[i]);
        }
        BrokerLog log = new BrokerLog("broker.log");
        log.note("---- HTTP broker starting");
        Tokens tokens = new Tokens(Path.of(tokensFile));
        log.note("read " + tokens.size() + " tokens from " + tokensFile);
        Hub hub = new Hub(Path.of(data), log);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 100);   // all addresses (0.0.0.0)
        server.createContext("/", new HttpBroker(hub, tokens, log)::handle);
        server.setExecutor(Executors.newCachedThreadPool());   // a thread per request (a subscriber keeps its thread)
        server.start();
        log.note("listening on port " + port + ", addresses: " + addresses());
    }

    // =================================================================== routing

    private void handle(HttpExchange ex) {
        String client = client(ex);
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String[] p = path.split("/");                       // "/topics/grades/messages" -> ["", "topics", "grades", "messages"]
        try {
            if (path.equals("/topics") || path.equals("/topics/")) {
                if (!method.equals("GET")) notAllowed(ex, client, "GET", null);
                else listTopics(ex, client);
            } else if (p.length == 4 && p[0].isEmpty() && p[1].equals("topics")
                    && (p[3].equals("messages") || p[3].equals("stream"))) {
                String topic = p[2];
                if (!Hub.validTopic(topic)) {
                    error(ex, client, method + " " + path, null, 400, "a topic name is 1-40 letters, digits, '_' or '-'");
                } else if (p[3].equals("messages")) {
                    if (!method.equals("POST")) notAllowed(ex, client, "POST", topic);
                    else publish(ex, client, topic);
                } else {
                    if (!method.equals("GET")) notAllowed(ex, client, "GET", topic);
                    else stream(ex, client, topic);
                }
            } else {
                error(ex, client, method + " " + path, null, 404, "no such resource; see GET /topics");
            }
        } catch (Throwable e) {                              // never crash because of a request
            log.line(client, method + " " + path, null, -1, "500 error: " + e);
            try {
                send(ex, 500, "{\"error\":" + Json.quote("internal error: " + e.getMessage()) + "}");
            } catch (Exception ignored) {                    // the answer may have started already
            }
        } finally {
            ex.close();
        }
    }

    // =================================================================== POST /topics/{topic}/messages

    private void publish(HttpExchange ex, String client, String topic) throws IOException {
        // ---- Task 3: who is it?
        String token = Tokens.fromBearer(ex.getRequestHeaders().getFirst("Authorization"));
        if (tokens.find(token) == null) {
            ex.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"broker\"");
            error(ex, client, "PUBLISH", topic, 401, token == null ? "a token is needed: Authorization: Bearer <token>"
                    : "unknown token");
            return;
        }

        // ---- the body: {"sender": "...", "body": "..."}
        byte[] raw = readAtMost(ex.getRequestBody(), MAX_REQUEST);
        if (raw == null) {
            error(ex, client, "PUBLISH", topic, 413, "the request is larger than " + MAX_REQUEST + " bytes");
            return;
        }
        Map<String, Object> json;
        try {
            json = Json.parseObject(new String(raw, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            error(ex, client, "PUBLISH", topic, 400, e.getMessage());
            return;
        }
        if (!(json.get("sender") instanceof String sender) || !Hub.validSender(sender)) {
            error(ex, client, "PUBLISH", topic, 400, "\"sender\" must be a name of 1-30 letters, digits, '_' or '-'");
            return;
        }
        if (!(json.get("body") instanceof String body) || body.isBlank() || body.length() > Hub.MAX_BODY) {
            error(ex, client, "PUBLISH", topic, 400, "\"body\" must be a text of 1-" + Hub.MAX_BODY + " characters");
            return;
        }

        // ---- Task 3: may this token publish here, as this sender?
        if (tokens.check(token, topic, sender) == Tokens.Check.FORBIDDEN) {
            Tokens.Entry who = tokens.find(token);
            error(ex, client, "PUBLISH", topic, 403, "the token of '" + who.name() + "' may publish only to "
                    + String.join(",", who.topics()) + ", as '" + who.name() + "'");
            return;
        }

        // ---- Task 1: id + time, into the queue, answer at once
        Message m = hub.publish(topic, sender, body, client, "202 Accepted");
        send(ex, 202, m.toJson());
    }

    // =================================================================== GET /topics/{topic}/stream

    private void stream(HttpExchange ex, String client, String topic) throws IOException {
        long after = -1;
        String q = ex.getRequestURI().getQuery();
        if (q != null && q.startsWith("after=")) {
            try {
                after = Long.parseLong(q.substring(6));
                if (after < 0) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                error(ex, client, "SUBSCRIBE", topic, 400, "after must be a message id (0, 1, 2, ...)");
                return;
            }
        }
        Hub.Subscription s = hub.subscribe(topic, client, after);
        log.line(client, "SUBSCRIBE", topic, -1, "200 OK, from id " + (s.lastSent() + 1));
        Message m = null;
        try {
            ex.getResponseHeaders().set("Content-Type", "application/x-ndjson; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-cache");
            ex.getResponseHeaders().set("X-Last-Id", String.valueOf(s.lastSent()));   // where the stream starts
            ex.sendResponseHeaders(200, 0);                  // length 0 = chunked: the answer has no end
            OutputStream out = ex.getResponseBody();
            out.flush();
            while (!s.isClosed()) {
                m = s.next(HEARTBEAT_MS);
                if (m == null) {
                    out.write('\n');                         // heartbeat: shows us soon if the subscriber is gone
                } else {
                    out.write((m.toJson() + "\n").getBytes(StandardCharsets.UTF_8));
                }
                out.flush();
                if (m != null) {
                    s.written(m);
                    log.line(client, "DELIVER", topic, m.id(), "delivered");
                }
            }
        } catch (IOException e) {                            // cannot write: the subscriber is gone
            if (m != null) log.line(client, "DELIVER", topic, m.id(), "failed: " + e.getMessage());
            hub.unsubscribe(s, "gone (cannot write to it)");
        } catch (InterruptedException e) {
            hub.unsubscribe(s, "broker stopping");
        }
    }

    // =================================================================== GET /topics

    private void listTopics(HttpExchange ex, String client) throws IOException {
        StringBuilder sb = new StringBuilder("{\"topics\":[");
        boolean first = true;
        for (Map.Entry<String, long[]> e : hub.sizes().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"topic\":").append(Json.quote(e.getKey()))
              .append(",\"messages\":").append(e.getValue()[0])
              .append(",\"subscribers\":").append(e.getValue()[1]).append('}');
        }
        sb.append("]}");
        send(ex, 200, sb.toString());
        log.line(client, "LIST", null, -1, "200 OK");
    }

    // =================================================================== helpers

    private void notAllowed(HttpExchange ex, String client, String allow, String topic) throws IOException {
        ex.getResponseHeaders().set("Allow", allow);
        error(ex, client, ex.getRequestMethod() + " " + ex.getRequestURI().getPath(), topic, 405,
                "use " + allow + " here");
    }

    /** An error answer: {"error": "..."}, and a line in the log. */
    private void error(HttpExchange ex, String client, String what, String topic, int code, String why)
            throws IOException {
        send(ex, code, "{\"error\":" + Json.quote(why) + "}");
        log.line(client, what, topic, -1, code + " " + reason(code) + ": " + why);
    }

    private static void send(HttpExchange ex, int code, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }

    static String reason(int code) {
        return switch (code) {
            case 200 -> "OK";
            case 202 -> "Accepted";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 413 -> "Content Too Large";
            default -> "Error";
        };
    }

    /** The whole body, or null if it is longer than max. */
    private static byte[] readAtMost(InputStream in, int max) throws IOException {
        byte[] b = in.readNBytes(max + 1);
        return b.length > max ? null : b;
    }

    private static String client(HttpExchange ex) {
        InetSocketAddress a = ex.getRemoteAddress();
        return a.getAddress().getHostAddress() + ":" + a.getPort();
    }

    /** The IPv4 addresses of this computer, so the others know where to connect. */
    static String addresses() {
        StringBuilder sb = new StringBuilder();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) sb.append(sb.length() == 0 ? "" : ", ").append(a.getHostAddress());
                }
            }
        } catch (IOException ignored) {
        }
        return sb.length() == 0 ? "127.0.0.1" : sb.toString();
    }
}
