package websocket;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import server.Server;
import websocket.messages.ErrorMessage;
import websocket.messages.ServerMessage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

public class WebSocketConnectionTests {
    @Test
    void receivesResponseAndClosesConnection() throws Exception{
        Server server = new Server();
        WebSocket socket = null;

        try {
            int port = server.run(0);

            CompletableFuture<String> response = new CompletableFuture<>();
            CompletableFuture<Integer> closed = new CompletableFuture<>();

            WebSocket.Listener listener = new WebSocket.Listener() {
                private final StringBuilder message = new StringBuilder();

                @Override
                public void onOpen(WebSocket webSocket) {
                    webSocket.request(1);
                }

                @Override
                public CompletionStage<?> onText(
                        WebSocket webSocket, CharSequence data, boolean last) {
                    message.append(data);

                    if (last) {
                        response.complete(message.toString());
                        message.setLength(0);
                    }

                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(
                        WebSocket webSocket, int statusCode, String reason) {
                    closed.complete(statusCode);
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    response.completeExceptionally(error);
                    closed.completeExceptionally(error);
                }
            };

            socket = HttpClient.newHttpClient()
                    .newWebSocketBuilder()
                    .buildAsync(URI.create("ws://localhost:" + port + "/ws"),
                            listener)
                    .get(5, TimeUnit.SECONDS);

            socket.sendText("test message", true)
                    .get(5, TimeUnit.SECONDS);

            String json = response.get(5, TimeUnit.SECONDS);
            ErrorMessage error = new Gson().fromJson(json, ErrorMessage.class);

            assertEquals(ServerMessage.ServerMessageType.ERROR,
                    error.getServerMessageType());

            assertEquals("Error: Game commands are not implemented yet.",
                    error.getErrorMessage());

            socket.sendClose(WebSocket.NORMAL_CLOSURE, "Test finished")
                    .get(5, TimeUnit.SECONDS);

            assertEquals(WebSocket.NORMAL_CLOSURE,
                    closed.get(5, TimeUnit.SECONDS).intValue());
        }
        finally {
            if (socket != null) {
                socket.abort();
            }
            server.stop();
        }
    }
}