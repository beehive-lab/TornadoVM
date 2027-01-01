package demo.app;

import java.nio.ByteOrder;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import io.quarkus.websockets.next.OnBinaryMessage;
import io.quarkus.websockets.next.OnClose;
import io.quarkus.websockets.next.OnOpen;
import io.quarkus.websockets.next.WebSocket;
import io.quarkus.websockets.next.WebSocketConnection;
import io.vertx.core.buffer.Buffer;
import jakarta.inject.Inject;

/** Fingers in, pictures out. The connection comes as a parameter: an injected one does not work on the GPU thread. */
@WebSocket(path = "/pond")
public class PondSocket {

    private static final Map<String, Consumer<byte[]>> PAGES = new ConcurrentHashMap<>();

    @Inject
    Pond pond;

    @OnOpen
    void open(WebSocketConnection connection) {
        Consumer<byte[]> page = picture -> connection.sendBinary(Buffer.buffer(picture)).subscribe().with(done -> { }, failed -> { });
        PAGES.put(connection.id(), page);
        pond.watch(page);
    }

    @OnClose
    void close(WebSocketConnection connection) {
        var page = PAGES.remove(connection.id());
        if (page != null) {
            pond.leave(page);
        }
    }

    @OnBinaryMessage
    void touch(Buffer message) {
        if (message.length() == 8) {
            var numbers = java.nio.ByteBuffer.wrap(message.getBytes()).order(ByteOrder.LITTLE_ENDIAN);
            pond.touch(numbers.getFloat(), numbers.getFloat());
        }
    }
}
