package client;

import chess.ChessMove;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public class WebSocketCommunicator
        implements WebSocket.Listener, AutoCloseable {

    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    private final Gson gson = new Gson();
    private final ServerMessageObserver observer;
    private final StringBuilder incomingMessage = new StringBuilder();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final AtomicBoolean disconnected = new AtomicBoolean();

    private volatile boolean closing;
    private final WebSocket socket;

    public WebSocketCommunicator(int port, ServerMessageObserver observer)
            throws IOException, InterruptedException {

        this.observer = observer;

        var connection = HTTP_CLIENT.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"),
                        this);

        try {
            socket = connection.get();
        }
        catch (ExecutionException exception) {
            throw new IOException(
                    "Could not connect to the game server.",
                    exception.getCause());
        }
        catch (InterruptedException exception) {
            closing = true;
            connection.thenAccept(WebSocket::abort);
            throw exception;
        }
    }

    public void connect(String authToken, int gameID)
            throws IOException, InterruptedException {

        send(new UserGameCommand(
                UserGameCommand.CommandType.CONNECT,
                authToken,
                gameID));
    }

    public void makeMove(String authToken, int gameID, ChessMove move)
            throws IOException, InterruptedException {

        send(new MakeMoveCommand(authToken, gameID, move));
    }

    public void leave(String authToken, int gameID)
            throws IOException, InterruptedException {

        send(new UserGameCommand(
                UserGameCommand.CommandType.LEAVE,
                authToken,
                gameID));
    }

    public void resign(String authToken, int gameID)
            throws IOException, InterruptedException {

        send(new UserGameCommand(
                UserGameCommand.CommandType.RESIGN,
                authToken,
                gameID));
    }

    private synchronized void send(UserGameCommand command)
            throws IOException, InterruptedException {

        if (closing || disconnected.get() || socket.isOutputClosed()) {
            throw new IOException("The game connection is closed.");
        }

        try {
            socket.sendText(gson.toJson(command), true)
                    .get(5, TimeUnit.SECONDS);
        }
        catch (ExecutionException | TimeoutException exception) {
            socket.abort();
            reportDisconnected();

            throw new IOException(
                    "Could not send the game command.", exception);
        }
        catch (InterruptedException exception) {
            socket.abort();
            reportDisconnected();
            throw exception;
        }
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(
            WebSocket webSocket, CharSequence data, boolean last) {

        incomingMessage.append(data);

        try {
            if (last) {
                String json = incomingMessage.toString();
                incomingMessage.setLength(0);

                ServerMessage message = readMessage(json);
                observer.notify(message);
            }
        }
        catch (JsonParseException exception) {
            observer.notify(
                    new ErrorMessage("Could not read the server response."));
        }
        finally {
            webSocket.request(1);
        }

        return null;
    }

    private ServerMessage readMessage(String json) {
        ServerMessage message = gson.fromJson(json, ServerMessage.class);

        if (message == null || message.getServerMessageType() == null) {
            throw new JsonParseException("Missing message type.");
        }

        return switch (message.getServerMessageType()) {
            case LOAD_GAME -> gson.fromJson(json, LoadGameMessage.class);
            case ERROR -> gson.fromJson(json, ErrorMessage.class);
            case NOTIFICATION -> gson.fromJson(json, NotificationMessage.class);
        };
    }

    @Override
    public CompletionStage<?> onClose(
            WebSocket webSocket, int statusCode, String reason) {

        closed.complete(null);
        reportDisconnected();
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        webSocket.abort();
        closed.complete(null);
        reportDisconnected();
    }

    private void reportDisconnected() {
        if (disconnected.compareAndSet(false, true) && !closing) {
            observer.onDisconnected();
        }
    }

    @Override
    public void close() {
        closing = true;

        try {
            if (!socket.isOutputClosed()) {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "Leaving")
                        .thenCompose(ignored -> closed)
                        .get(5, TimeUnit.SECONDS);
            }
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        catch (ExecutionException | TimeoutException exception) {
        }
        finally {
            socket.abort();
        }
    }
}