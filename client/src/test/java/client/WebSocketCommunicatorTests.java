package client;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import org.junit.jupiter.api.*;
import server.Server;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

public class WebSocketCommunicatorTests {
    private static Server server;
    private static ServerFacade facade;
    private static int port;

    @BeforeAll
    static void startServer() {
        server = new Server();
        port = server.run(0);
        facade = new ServerFacade(port);
    }

    @BeforeEach
    void clearDatabase() throws Exception {
        facade.clear();
    }

    @AfterAll
    static void stopServer() {
        server.stop();
    }

    private ServerMessage nextMessage(
            BlockingQueue<ServerMessage> messages)
            throws InterruptedException {

        ServerMessage message = messages.poll(5, TimeUnit.SECONDS);
        assertNotNull(message, "Expected a message from the server.");
        return message;
    }

    @Test
    void connectReceivesGame() throws Exception {
        var user = facade.register(
                "player1", "password", "player1@example.com");
        int gameID = facade.createGame(user.authToken(), "Test Game");
        BlockingQueue<ServerMessage> messages = new LinkedBlockingQueue<>();

        try (var communicator =
                     new WebSocketCommunicator(port, messages::add)) {

            communicator.connect(user.authToken(), gameID);
            LoadGameMessage message = assertInstanceOf(
                    LoadGameMessage.class, nextMessage(messages));
            assertEquals(
                    new ChessGame().getBoard(),
                    message.getGame().getBoard());
        }
    }

    @Test
    void invalidTokenReceivesError() throws Exception {
        var user = facade.register(
                "player1", "password", "player1@example.com");
        int gameID = facade.createGame(user.authToken(), "Test Game");
        BlockingQueue<ServerMessage> messages = new LinkedBlockingQueue<>();

        try (var communicator =
                     new WebSocketCommunicator(port, messages::add)) {

            communicator.connect("invalid-token", gameID);

            ErrorMessage message = assertInstanceOf(
                    ErrorMessage.class, nextMessage(messages));

            assertEquals(
                    "Error: Session is no longer valid.",
                    message.getErrorMessage());
        }
    }

    @Test
    void moveResignAndLeaveReachServer() throws Exception {
        var user = facade.register(
                "player1", "password", "player1@example.com");
        String token = user.authToken();
        int gameID = facade.createGame(token, "Test Game");
        facade.joinGame(token, "WHITE", gameID);
        BlockingQueue<ServerMessage> messages = new LinkedBlockingQueue<>();

        try (var communicator =
                     new WebSocketCommunicator(port, messages::add)) {

            communicator.connect(token, gameID);
            assertInstanceOf(LoadGameMessage.class, nextMessage(messages));

            ChessPosition start = new ChessPosition(2, 5);
            ChessPosition end = new ChessPosition(4, 5);

            communicator.makeMove(
                    token, gameID, new ChessMove(start, end, null));

            LoadGameMessage moved = assertInstanceOf(
                    LoadGameMessage.class, nextMessage(messages));

            assertNull(moved.getGame().getBoard().getPiece(start));
            assertNotNull(moved.getGame().getBoard().getPiece(end));
            assertEquals(
                    ChessGame.TeamColor.BLACK,
                    moved.getGame().getTeamTurn());

            communicator.resign(token, gameID);

            NotificationMessage resigned = assertInstanceOf(
                    NotificationMessage.class, nextMessage(messages));

            assertTrue(resigned.getMessage().contains("player1"));
            assertTrue(resigned.getMessage().contains("resigned"));

            communicator.leave(token, gameID);
            communicator.connect(token, gameID);

            LoadGameMessage reconnected = assertInstanceOf(
                    LoadGameMessage.class, nextMessage(messages));

            assertTrue(reconnected.getGame().isGameOver());

            var saved = facade.listGames(token).games().iterator().next();
            assertNull(saved.whiteUsername());
        }
    }
}