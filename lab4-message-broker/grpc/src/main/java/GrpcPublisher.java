import broker.BrokerGrpc;
import broker.ListTopicsRequest;
import broker.PublishReply;
import broker.PublishRequest;
import broker.TopicInfo;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Part 2: a publisher over gRPC. The same parameters as in Part 1:
 *
 *   java -cp target/broker-grpc.jar GrpcPublisher <broker host:port> <topic> <name> [token]
 *
 * Typed:  a line of text -> Publish;   /topics -> ListTopics;   /quit -> stop
 */
public final class GrpcPublisher {

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                StandardCharsets.UTF_8));
        if (args.length < 3) {
            System.out.println("Usage: java -cp target/broker-grpc.jar GrpcPublisher <broker host:port> <topic> <name> [token]");
            return;
        }
        String target = args[0];
        String topic = args[1];
        String name = args[2];
        String token = args.length > 3 ? args[3] : null;

        ManagedChannel channel = ManagedChannelBuilder.forTarget(target).usePlaintext().build();  // HTTP/2, no TLS
        BrokerGrpc.BrokerBlockingStub stub = BrokerGrpc.newBlockingStub(channel);
        if (token != null) {                                 // Task 3: the token goes in the metadata of every call
            Metadata md = new Metadata();
            md.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
            stub = stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(md));
        }

        System.out.println("Publishing to " + target + ", topic " + topic + ", as " + name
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
                    for (TopicInfo t : stub.withDeadlineAfter(10, TimeUnit.SECONDS)
                            .listTopics(ListTopicsRequest.getDefaultInstance()).getTopicsList()) {
                        System.out.println("  " + t.getTopic() + ": " + t.getMessages() + " messages, "
                                + t.getSubscribers() + " subscribers");
                    }
                } else {
                    // a call that looks like a method call: one request, one answer
                    PublishReply r = stub.withDeadlineAfter(10, TimeUnit.SECONDS).publish(PublishRequest.newBuilder()
                            .setTopic(topic).setSender(name).setBody(line).build());
                    System.out.println("  OK: id " + r.getId() + " in " + r.getMessage().getTopic());
                }
            } catch (StatusRuntimeException e) {             // the broker's answer was an error status
                System.out.println("  " + e.getStatus().getCode() + ": " + e.getStatus().getDescription());
            }
        }
        channel.shutdown();
    }
}
