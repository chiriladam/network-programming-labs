import broker.BrokerGrpc;
import broker.ListTopicsRequest;
import broker.SubscribeRequest;
import broker.TopicInfo;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;

/**
 * Part 2: a subscriber over gRPC. Shows the messages exactly as in Part 1:
 *
 *   java -cp target/broker-grpc.jar GrpcSubscriber <broker host:port> <topic>
 *   [grades] teacher: Lab 3 grades are online   (#17)
 *
 * Subscribe is a server-streaming call: one request, then a stream of Message
 * that stays open. If the stream breaks (the broker restarts), the subscriber
 * subscribes again with after = the last id it showed, so it misses nothing.
 */
public final class GrpcSubscriber {

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                StandardCharsets.UTF_8));
        if (args.length < 2) {
            System.out.println("Usage: java -cp target/broker-grpc.jar GrpcSubscriber <broker host:port> <topic>");
            return;
        }
        String target = args[0];
        String topic = args[1];
        ManagedChannel channel = ManagedChannelBuilder.forTarget(target).usePlaintext().build();
        BrokerGrpc.BrokerBlockingStub stub = BrokerGrpc.newBlockingStub(channel);
        long lastId = -1;                                    // not known yet

        while (true) {
            try {
                // ListTopics first: a gRPC stream connects only when the first message is read,
                // so this short call is what shows us now whether the broker is there.
                long now = currentLastId(stub, topic);
                if (lastId < 0) lastId = now;                // the first time: only what comes after now
                Iterator<broker.Message> stream = stub.subscribe(
                        SubscribeRequest.newBuilder().setTopic(topic).setAfter(lastId).build());
                System.out.println("* Subscribed to " + topic + " at " + target + " (from id " + (lastId + 1)
                        + "). Waiting for messages...");
                while (stream.hasNext()) {                   // blocks until the broker sends the next message
                    broker.Message m = stream.next();
                    if (m.getId() <= lastId) continue;       // already shown
                    lastId = m.getId();
                    System.out.println("[" + m.getTopic() + "] " + m.getSender() + ": " + clean(m.getBody())
                            + "   (#" + m.getId() + ")");
                }
                System.out.println("* The broker closed the stream.");
            } catch (StatusRuntimeException e) {
                Status.Code c = e.getStatus().getCode();
                if (c == Status.Code.INVALID_ARGUMENT) {     // e.g. a bad topic name: retrying will not help
                    System.out.println("! " + c + ": " + e.getStatus().getDescription());
                    break;
                }
                System.out.println("* No connection to the broker (" + c + ").");
            }
            System.out.println("* Connecting again in 3 s...");
            Thread.sleep(3000);
        }
        channel.shutdownNow();
    }

    /** The id of the last message of the topic now (0 if it has none), from ListTopics. */
    private static long currentLastId(BrokerGrpc.BrokerBlockingStub stub, String topic) {
        for (TopicInfo t : stub.withDeadlineAfter(10, TimeUnit.SECONDS)
                .listTopics(ListTopicsRequest.getDefaultInstance()).getTopicsList()) {
            if (t.getTopic().equals(topic)) return t.getMessages();   // ids are 1..n, so the last id = the size
        }
        return 0;
    }

    static String clean(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(Character.isISOControl(c) ? '?' : c);
        return sb.toString();
    }
}
