import broker.BrokerGrpc;
import broker.ListTopicsReply;
import broker.ListTopicsRequest;
import broker.PublishReply;
import broker.PublishRequest;
import broker.SubscribeRequest;
import broker.TopicInfo;
import com.google.protobuf.Timestamp;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

/**
 * Part 2: the broker over gRPC. The same Hub as Part 1 (topics, ids, queue,
 * delivery, files, tokens); only the way the programs talk changes:
 *
 *   Publish     unary:            one PublishRequest  -> one PublishReply (at once, with the id)
 *   Subscribe   server streaming: one SubscribeRequest -> a stream of Message, open for as long as the subscriber
 *   ListTopics  unary:            the topics and their sizes
 *
 *   java -cp target/broker-grpc.jar GrpcBroker [port] [--data <dir>] [--tokens <file>]
 *
 * The token travels in the metadata (the gRPC headers): "authorization: Bearer <token>".
 */
public final class GrpcBroker extends BrokerGrpc.BrokerImplBase {

    /** Put into the Context of every call by the interceptor below. */
    static final Context.Key<String> TOKEN = Context.key("token");
    static final Context.Key<String> CLIENT = Context.key("client");
    static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final Hub hub;
    private final Tokens tokens;
    private final BrokerLog log;

    GrpcBroker(Hub hub, Tokens tokens, BrokerLog log) {
        this.hub = hub;
        this.tokens = tokens;
        this.log = log;
    }

    public static void main(String[] args) throws Exception {
        int port = 9090;
        String data = "data";
        String tokensFile = "tokens.txt";
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--data") && i + 1 < args.length) data = args[++i];
            else if (args[i].equals("--tokens") && i + 1 < args.length) tokensFile = args[++i];
            else port = Integer.parseInt(args[i]);
        }
        BrokerLog log = new BrokerLog("broker.log");
        log.note("---- gRPC broker starting");
        Tokens tokens = new Tokens(Path.of(tokensFile));
        log.note("read " + tokens.size() + " tokens from " + tokensFile);
        Hub hub = new Hub(Path.of(data), log);

        Server server = ServerBuilder.forPort(port)                       // all addresses (0.0.0.0), HTTP/2
                .addService(ServerInterceptors.intercept(new GrpcBroker(hub, tokens, log), new ReadMetadata()))
                .build()
                .start();
        log.note("listening on port " + port + " (gRPC), addresses: " + addresses());
        server.awaitTermination();
    }

    /**
     * Runs before every call: takes the token out of the metadata, and the
     * address of the client out of the connection, and puts them in the Context
     * of the call, where the methods below read them.
     */
    static final class ReadMetadata implements ServerInterceptor {
        @Override
        public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata headers,
                                                          ServerCallHandler<Q, A> next) {
            SocketAddress a = call.getAttributes().get(Grpc.TRANSPORT_ATTR_REMOTE_ADDR);
            String client = a instanceof InetSocketAddress i
                    ? i.getAddress().getHostAddress() + ":" + i.getPort() : String.valueOf(a);
            Context ctx = Context.current()
                    .withValue(TOKEN, Tokens.fromBearer(headers.get(AUTHORIZATION)))
                    .withValue(CLIENT, client);
            return Contexts.interceptCall(ctx, call, headers, next);
        }
    }

    // =================================================================== Publish

    @Override
    public void publish(PublishRequest req, StreamObserver<PublishReply> answer) {
        String client = CLIENT.get();
        String token = TOKEN.get();
        String topic = req.getTopic();
        try {
            // ---- Task 3: who is it?
            if (tokens.find(token) == null) {
                fail(answer, "PUBLISH", client, topic, Status.UNAUTHENTICATED, token == null
                        ? "a token is needed in the metadata: authorization: Bearer <token>" : "unknown token");
                return;
            }
            // ---- the request
            if (!Hub.validTopic(topic)) {
                fail(answer, "PUBLISH", client, topic, Status.INVALID_ARGUMENT, "a topic name is 1-40 letters, digits, '_' or '-'");
                return;
            }
            if (!Hub.validSender(req.getSender())) {
                fail(answer, "PUBLISH", client, topic, Status.INVALID_ARGUMENT, "sender must be a name of 1-30 letters, digits, '_' or '-'");
                return;
            }
            String body = req.getBody();
            if (body.isBlank() || body.length() > Hub.MAX_BODY) {
                fail(answer, "PUBLISH", client, topic, Status.INVALID_ARGUMENT, "body must be a text of 1-" + Hub.MAX_BODY + " characters");
                return;
            }
            // ---- Task 3: may this token publish here, as this sender?
            if (tokens.check(token, topic, req.getSender()) == Tokens.Check.FORBIDDEN) {
                Tokens.Entry who = tokens.find(token);
                fail(answer, "PUBLISH", client, topic, Status.PERMISSION_DENIED, "the token of '" + who.name()
                        + "' may publish only to " + String.join(",", who.topics()) + ", as '" + who.name() + "'");
                return;
            }
            // ---- Task 1: id + time, into the queue, answer at once
            Message m = hub.publish(topic, req.getSender(), body, client, "OK");
            answer.onNext(PublishReply.newBuilder().setId(m.id()).setMessage(toProto(m)).build());
            answer.onCompleted();
        } catch (IOException e) {
            fail(answer, "PUBLISH", client, topic, Status.INTERNAL, "cannot save the message: " + e.getMessage());
        } catch (RuntimeException e) {                       // never crash because of a request
            fail(answer, "PUBLISH", client, topic, Status.INTERNAL, "internal error: " + e);
        }
    }

    // =================================================================== Subscribe

    @Override
    public void subscribe(SubscribeRequest req, StreamObserver<broker.Message> answer) {
        String client = CLIENT.get();
        String topic = req.getTopic();
        if (!Hub.validTopic(topic)) {
            fail(answer, "SUBSCRIBE", client, topic, Status.INVALID_ARGUMENT, "a topic name is 1-40 letters, digits, '_' or '-'");
            return;
        }
        if (req.hasAfter() && req.getAfter() < 0) {
            fail(answer, "SUBSCRIBE", client, topic, Status.INVALID_ARGUMENT, "after must be a message id (0, 1, 2, ...)");
            return;
        }
        ServerCallStreamObserver<broker.Message> stream = (ServerCallStreamObserver<broker.Message>) answer;
        Hub.Subscription s = hub.subscribe(topic, client, req.hasAfter() ? req.getAfter() : -1);
        // the subscriber closed the stream or vanished: gRPC tells us, we forget it
        stream.setOnCancelHandler(() -> hub.unsubscribe(s, "gone (stream cancelled)"));
        log.line(client, "SUBSCRIBE", topic, -1, "OK, stream open, from id " + (s.lastSent() + 1));

        // The stream stays open: a thread of its own writes the outbox of this
        // subscriber into it, and this method returns, so gRPC is free to tell us
        // about the cancellation.
        Thread writer = new Thread(() -> {
            Message m = null;
            try {
                while (!s.isClosed() && !stream.isCancelled()) {
                    m = s.next(1000);
                    if (m == null) continue;
                    stream.onNext(toProto(m));
                    s.written(m);
                    log.line(client, "DELIVER", topic, m.id(), "delivered");
                }
                if (s.isClosed() && !stream.isCancelled()) {          // dropped by the broker: outbox full
                    stream.onError(Status.RESOURCE_EXHAUSTED.withDescription("too slow, dropped").asRuntimeException());
                }
            } catch (StatusRuntimeException | IllegalStateException e) {   // the stream is already closed
                if (m != null) log.line(client, "DELIVER", topic, m.id(), "failed: " + e.getMessage());
                hub.unsubscribe(s, "gone (cannot write to it)");
            } catch (InterruptedException e) {
                hub.unsubscribe(s, "broker stopping");
            }
        }, "subscriber " + client);
        writer.setDaemon(true);
        writer.start();
    }

    // =================================================================== ListTopics

    @Override
    public void listTopics(ListTopicsRequest req, StreamObserver<ListTopicsReply> answer) {
        ListTopicsReply.Builder r = ListTopicsReply.newBuilder();
        for (Map.Entry<String, long[]> e : hub.sizes().entrySet()) {
            r.addTopics(TopicInfo.newBuilder().setTopic(e.getKey())
                    .setMessages(e.getValue()[0]).setSubscribers((int) e.getValue()[1]));
        }
        answer.onNext(r.build());
        answer.onCompleted();
        log.line(CLIENT.get(), "LIST", null, -1, "OK");
    }

    // =================================================================== helpers

    /** Ends the call with an error status, and a line in the log. */
    private void fail(StreamObserver<?> answer, String what, String client, String topic, Status status, String why) {
        answer.onError(status.withDescription(why).asRuntimeException());
        log.line(client, what, Hub.validTopic(topic) ? topic : null, -1, status.getCode() + ": " + why);
    }

    static broker.Message toProto(Message m) {
        Instant t = Instant.parse(m.time());
        return broker.Message.newBuilder()
                .setId(m.id()).setTopic(m.topic()).setSender(m.sender()).setBody(m.body())
                .setTime(Timestamp.newBuilder().setSeconds(t.getEpochSecond()).setNanos(t.getNano()))
                .build();
    }

    static String addresses() {
        StringBuilder sb = new StringBuilder();
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address) sb.append(sb.length() == 0 ? "" : ", ").append(a.getHostAddress());
                }
            }
        } catch (IOException ignored) {
        }
        return sb.length() == 0 ? "127.0.0.1" : sb.toString();
    }
}
