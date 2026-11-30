import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The heart of the broker, the same for HTTP (Part 1) and gRPC (Part 2):
 * the topics with their messages, the queue, the delivery, and the files on disk.
 *
 *   publish()   (many request threads = the PRODUCERS)
 *               gives the message the next id of its topic and the time,
 *               saves the topic to disk, puts the message in the QUEUE, returns.
 *               It does not wait for any subscriber.
 *
 *   delivery    (one background thread = the CONSUMER)
 *               takes the messages out of the queue, in order, and hands each
 *               one to every subscriber of its topic (into the subscriber's outbox).
 *
 *   subscriber  every subscriber has an outbox; the thread of its connection
 *               (HTTP answer / gRPC stream) writes the outbox to the network.
 *               A subscriber that is gone fails to write and is forgotten,
 *               a subscriber that does not read is dropped when its outbox is full:
 *               neither of them stops the delivery to the others.
 */
public final class Hub {

    public static final int MAX_BODY = 1000;                 // characters in a message
    public static final int OUTBOX_SIZE = 10_000;            // messages waiting for one subscriber

    /** One topic: its messages, in order, and its subscribers. */
    static final class Topic {
        final String name;
        final List<Message> messages = new ArrayList<>();    // guarded by `this`
        final Set<Subscription> subscribers = new CopyOnWriteArraySet<>();
        long lastId;                                         // guarded by `this`

        Topic(String name) {
            this.name = name;
        }
    }

    /** A subscription to one topic. */
    public static final class Subscription {
        public final String topic;
        public final String client;                          // "ip:port", for the log
        private final BlockingQueue<Message> outbox = new LinkedBlockingQueue<>(OUTBOX_SIZE);
        private volatile long lastSent;                      // id of the last message written
        private volatile boolean closed;

        Subscription(String topic, String client, long after) {
            this.topic = topic;
            this.client = client;
            this.lastSent = after;
        }

        /**
         * The next message to write, or null if none arrived within the time.
         * Skips messages already written (a message can be both in the history
         * sent at the start and in the queue).
         */
        public Message next(long timeoutMs) throws InterruptedException {
            long end = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long left = end - System.currentTimeMillis();
                Message m = outbox.poll(Math.max(left, 0), TimeUnit.MILLISECONDS);
                if (m == null || m.id() > lastSent) return m;
            }
        }

        /** The id of the last message written (at the start: where the stream starts). */
        public long lastSent() {
            return lastSent;
        }

        /** Called after m was written to the network. */
        public void written(Message m) {
            lastSent = m.id();
        }

        public boolean isClosed() {
            return closed;
        }
    }

    private final Map<String, Topic> topics = new ConcurrentHashMap<>();
    private final BlockingQueue<Message> queue = new LinkedBlockingQueue<>();
    private final Path dataDir;
    private final BrokerLog log;

    public Hub(Path dataDir, BrokerLog log) throws IOException {
        this.dataDir = dataDir;
        this.log = log;
        Files.createDirectories(dataDir);
        load();
        Thread delivery = new Thread(this::deliver, "delivery");
        delivery.setDaemon(true);
        delivery.start();
    }

    public static boolean validTopic(String t) {
        return t != null && t.matches("[A-Za-z0-9_-]{1,40}");
    }

    public static boolean validSender(String s) {
        return s != null && s.matches("[A-Za-z0-9_-]{1,30}");
    }

    // =================================================================== publish (the producers)

    /** Adds the message to its topic, saves the topic, queues the message. Returns it with its id and time. */
    public Message publish(String topicName, String sender, String body, String client, String result)
            throws IOException {
        Topic t = topics.computeIfAbsent(topicName, Topic::new);
        synchronized (t) {                                   // one publish at a time per topic: no lost or equal ids
            Message m = new Message(t.lastId + 1, topicName, sender, body, Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
            t.messages.add(m);
            try {
                save(t);                                     // on disk BEFORE we answer 202
            } catch (IOException e) {
                t.messages.remove(t.messages.size() - 1);    // not saved: as if it never happened
                throw e;
            }
            t.lastId = m.id();
            log.line(client, "PUBLISH", topicName, m.id(), result + " (from " + sender + ")");
            queue.add(m);                                    // inside the lock: the queue has the ids in order
            return m;
        }
    }

    // =================================================================== delivery (the consumer)

    private void deliver() {
        while (true) {
            Message m;
            try {
                m = queue.take();                            // waits until there is a message
            } catch (InterruptedException e) {
                return;
            }
            Topic t = topics.get(m.topic());
            for (Subscription s : t.subscribers) {
                if (!s.outbox.offer(m)) {                    // full: this subscriber does not read
                    unsubscribe(s, "outbox full, the subscriber does not read");
                }
            }
        }
    }

    // =================================================================== subscribers

    /**
     * Subscribes to a topic. after = -1: only new messages. after = N >= 0: first
     * the stored messages with id > N (a subscriber that reconnects), then the new ones.
     */
    public Subscription subscribe(String topicName, String client, long after) {
        Topic t = topics.computeIfAbsent(topicName, Topic::new);
        synchronized (t) {                                   // no publish between the history and the registration
            long from = after < 0 ? t.lastId : after;
            Subscription s = new Subscription(topicName, client, from);
            for (Message m : t.messages) {
                if (m.id() > from) s.outbox.offer(m);
            }
            t.subscribers.add(s);
            return s;
        }
    }

    public void unsubscribe(Subscription s, String why) {
        Topic t = topics.get(s.topic);
        if (t != null && t.subscribers.remove(s)) {
            s.closed = true;
            log.line(s.client, "UNSUBSCRIBE", s.topic, -1, why);
        }
    }

    /** topic -> {number of messages, number of subscribers}, sorted by name. */
    public Map<String, long[]> sizes() {
        Map<String, long[]> r = new TreeMap<>();
        for (Topic t : topics.values()) {
            synchronized (t) {
                if (!t.messages.isEmpty() || !t.subscribers.isEmpty()) {
                    r.put(t.name, new long[] {t.messages.size(), t.subscribers.size()});
                }
            }
        }
        return r;
    }

    // =================================================================== disk (Task 2)

    /**
     * Writes the whole topic to data/<topic>.jsonl, one message per line.
     * First to a temporary file, forced to the disk, then moved in the place of
     * the old one in one step: a broker killed in the middle of the write leaves
     * the old file whole (and at most a .tmp file, which is ignored).
     */
    private void save(Topic t) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Message m : t.messages) sb.append(m.toJson()).append('\n');
        Path file = dataDir.resolve(t.name + ".jsonl");
        Path tmp = dataDir.resolve(t.name + ".jsonl.tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ch.write(ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8)));
            ch.force(true);                                  // really on the disk, not only in a cache
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** At start: reads every data/<topic>.jsonl; the ids go on from the last one. */
    private void load() throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dataDir, "*.jsonl")) {
            for (Path f : files) {
                String name = f.getFileName().toString().replace(".jsonl", "");
                if (!validTopic(name)) continue;
                Topic t = new Topic(name);
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) continue;
                    Message m = Message.fromJson(line);
                    t.messages.add(m);
                    t.lastId = Math.max(t.lastId, m.id());
                }
                topics.put(name, t);
                log.note("loaded topic " + name + ": " + t.messages.size() + " messages, next id " + (t.lastId + 1));
            }
        }
    }
}
