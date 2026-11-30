/**
 * One message of a topic. The publisher gives the sender and the body; the
 * broker adds the topic, the id (1, 2, 3, ... in each topic) and the time.
 * The same class is used by the HTTP broker (Part 1) and the gRPC broker (Part 2).
 */
public record Message(long id, String topic, String sender, String body, String time) {

    /** As JSON: {"id":17,"topic":"grades","sender":"teacher","body":"...","time":"2026-12-01T10:15:30.123Z"} */
    public String toJson() {
        return "{\"id\":" + id
                + ",\"topic\":" + Json.quote(topic)
                + ",\"sender\":" + Json.quote(sender)
                + ",\"body\":" + Json.quote(body)
                + ",\"time\":" + Json.quote(time) + "}";
    }

    /** Reads a message written by toJson() (the files on disk, the answers of the broker). */
    public static Message fromJson(String text) {
        java.util.Map<String, Object> o = Json.parseObject(text);
        return new Message(
                ((Number) o.get("id")).longValue(),
                (String) o.get("topic"),
                (String) o.get("sender"),
                (String) o.get("body"),
                (String) o.get("time"));
    }
}
