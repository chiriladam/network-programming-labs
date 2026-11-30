# Laboratory Work 4: A Message Broker

**Network Programming** · Macari Chiril-Adam, Carazanu Augustin · FAF-243

Publishers send messages to a **topic**; the broker gives each message an id (1, 2, 3, … per topic) and the time,
saves it, puts it in a **queue**, and a background **delivery** thread sends it to every **subscriber** of that topic.
Publishers and subscribers only know the address of the broker.

- **Part 1 – HTTP:** a REST API with JSON on the JDK's own HTTP server (`com.sun.net.httpserver`), no framework.
- **Part 2 – gRPC:** the same broker, with a contract in Protocol Buffers (`grpc/src/main/proto/broker.proto`).

Both parts do the three tasks: **publish and deliver**, **restarts** (messages on disk, ids go on),
**strangers** (only publishers with a token may publish).

## Layout

| Folder | What |
|---|---|
| `core/` | shared by both parts: `Hub` (topics, ids, queue, delivery, files), `Tokens`, `BrokerLog`, `Message`, `Json` |
| `http/src/` | Part 1: `HttpBroker`, `Publisher`, `Subscriber` |
| `grpc/` | Part 2: `broker.proto`, `GrpcBroker`, `GrpcPublisher`, `GrpcSubscriber`, Maven build (`mvnw`) |
| `scripts/` | Windows PowerShell scripts |
| `tokens.txt` | the known publishers (Task 3) |

## Build

Requirements: **JDK 17+**. Part 2 also downloads Maven, gRPC and protoc the first time (internet needed).

| | Windows | macOS / Linux |
|---|---|---|
| Part 1 | `powershell -ExecutionPolicy Bypass -File scripts\build.ps1` | `javac -d http/out core/*.java http/src/*.java` |
| Part 2 | `powershell -ExecutionPolicy Bypass -File scripts\build.ps1 -Grpc` | `cd grpc && ./mvnw -q package && cd ..` |

## Run (from this folder)

Part 1 – HTTP (port 8080):
```
java -cp http/out HttpBroker 8080
java -cp http/out Subscriber <broker-ip>:8080 grades
java -cp http/out Publisher  <broker-ip>:8080 grades teacher teacher-7Hq2xP9cLm4v
```
Part 2 – gRPC (port 9090):
```
java -cp grpc/target/broker-grpc.jar GrpcBroker 9090
java -cp grpc/target/broker-grpc.jar GrpcSubscriber <broker-ip>:9090 grades
java -cp grpc/target/broker-grpc.jar GrpcPublisher  <broker-ip>:9090 grades teacher teacher-7Hq2xP9cLm4v
```
On Windows (`powershell -ExecutionPolicy Bypass -File scripts\...`):
```
scripts\broker.ps1                                   (add -Grpc for Part 2)
scripts\subscriber.ps1 -Topic grades                 (-Broker 192.168.1.5:8080 for another computer)
scripts\publisher.ps1  -Topic grades -Name teacher   (token taken from tokens.txt; -NoToken / -Token x to test 401)
```
In the publisher: type a line to publish it, `/topics` to list the topics, `/quit` to stop.
The subscriber shows `[grades] teacher: Lab 3 grades are online   (#17)`.

**Two computers:** start the broker on one; it prints its addresses. On Windows allow the ports once (admin
PowerShell): `scripts\firewall.ps1`.

## Part 1: the HTTP API

| Request | What it does | Answer |
|---|---|---|
| `POST /topics/{topic}/messages` | queues a message; body `{"sender": "...", "body": "..."}`, header `Authorization: Bearer <token>` | `202 Accepted` + the message |
| `GET /topics/{topic}/stream` | new messages, as they arrive: an answer that stays open, one JSON message per line (`application/x-ndjson`); `?after=N` first sends the stored messages with id > N | `200 OK` |
| `GET /topics` | the topics, with their number of messages and subscribers | `200 OK` |

A message: `{"id":17,"topic":"grades","sender":"teacher","body":"...","time":"2026-12-01T10:15:30.123Z"}`

Errors (always `{"error": "..."}` and a line in the log): `400` bad JSON / fields / topic name, `401` no or unknown
token (with `WWW-Authenticate: Bearer`), `403` token not allowed for this topic or sender, `404`, `405` (with `Allow`),
`413` body larger than 64 KB.

```
curl -X POST -H "Authorization: Bearer teacher-7Hq2xP9cLm4v" -d "{\"sender\":\"teacher\",\"body\":\"hi\"}" localhost:8080/topics/grades/messages
curl -N localhost:8080/topics/grades/stream
curl localhost:8080/topics
```

## Part 2: the gRPC contract

`Publish` (unary) → `PublishReply {id, message}`; `Subscribe` (server streaming) → a stream of `Message`, with an
optional `after`; `ListTopics` (unary). The token travels in the metadata `authorization: Bearer <token>`.
Errors: `UNAUTHENTICATED`, `PERMISSION_DENIED`, `INVALID_ARGUMENT`, `INTERNAL`.

## How it works

- **Publish (producers):** in `Hub.publish`, under the lock of its topic: next id, time, save the topic to disk, put
  the message in the queue. The answer (202 / OK) does not wait for any subscriber. One lock per topic, so two
  publishers never get the same id or lose a message.
- **Delivery (consumer):** one background thread takes the messages out of the queue, in order, and puts each one in
  the **outbox** of every subscriber of its topic. The connection of each subscriber (the open HTTP answer, or the
  gRPC stream) writes its outbox to the network. A subscriber that is gone fails to write and is forgotten; one that
  does not read is dropped when its outbox is full. Neither stops the others.
- **Restarts (Task 2):** every topic is `data/<topic>.jsonl`, one message per line. It is written to
  `<topic>.jsonl.tmp`, forced to the disk, then moved in the place of the old file in one atomic step, so a broker
  killed during a write keeps the old file whole. At start the files are read and the ids go on. A subscriber that
  loses the connection reconnects every 3 s with `after = last id`, so it misses nothing.
- **Strangers (Task 3):** `tokens.txt`, one line per publisher: `token  name  topics` (`*` = all).
- **Log:** `broker.log` and the console, one line per request and per delivery: time, client, what, topic, id, result.

## Tested (Part 1)


200 messages from two publishers at the same time (20 requests in parallel each): 200 different ids, 1–200 in order,
the same at both subscribers. A subscriber killed with `kill -9` is forgotten at the next write, the others go on.
Broker killed with `kill -9` and started again: nothing lost, ids go on, the subscribers reconnect by themselves.
No token / unknown token → 401, other topic or other sender → 403, bad JSON, missing fields, 1001 characters,
70 KB, bad topic name, wrong method, unknown path → 400 / 413 / 405 / 404, all logged.

## Tested (Part 2)

The same tests over gRPC (the jar built on Windows with `mvnw package`): delivery to two subscribers,
200 publishes in parallel from a **Python** gRPC client generated from the same `broker.proto` (200 different ids, in
order at both subscribers; it also shows that the contract works across languages), `UNAUTHENTICATED` without a token
or with an unknown one, `PERMISSION_DENIED` for another topic, `INVALID_ARGUMENT` for a bad topic or an empty body,
a subscriber killed with `kill -9` (forgotten at once: "stream cancelled"), and the broker killed and restarted
(ids go on, the subscriber reconnects with `after` and gets the message published while it was away).
