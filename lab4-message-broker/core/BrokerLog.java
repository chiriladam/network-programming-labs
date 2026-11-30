import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * The log of the broker: one line for every request and every delivery,
 * on the console and in broker.log:
 *
 *   time                     client                what          topic    id   result
 *   2026-12-01 10:15:30.123  192.168.1.5:53122     PUBLISH       grades   17   202 Accepted
 *   2026-12-01 10:15:30.125  192.168.1.7:51000     DELIVER       grades   17   delivered
 */
public final class BrokerLog {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private final PrintWriter file;

    public BrokerLog(String fileName) throws IOException {
        file = new PrintWriter(new FileWriter(fileName, true), true);
    }

    /** id < 0: no message id for this line. */
    public synchronized void line(String client, String what, String topic, long id, String result) {
        String s = String.format("%s  %-21s %-12s %-10s %4s  %s", LocalDateTime.now().format(TIME), client, what,
                topic == null ? "-" : topic, id < 0 ? "-" : String.valueOf(id), result);
        System.out.println(s);
        file.println(s);
    }

    public synchronized void note(String text) {
        String s = LocalDateTime.now().format(TIME) + "  " + text;
        System.out.println(s);
        file.println(s);
    }
}
