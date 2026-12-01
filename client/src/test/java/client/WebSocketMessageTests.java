package client;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import websocket.commands.MakeMoveCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketMessageTests {
    private final Gson gson = new Gson();

    @Test
    void moveCommandContainsRightFields() {
        ChessMove move = new ChessMove(
                new ChessPosition(2, 5),
                new ChessPosition(4, 5),
                null);

        MakeMoveCommand command = new MakeMoveCommand(
                "test-token", 7, move);

        var json = gson.toJsonTree(command).getAsJsonObject();

        assertEquals("MAKE_MOVE", json.get("commandType").getAsString());
        assertEquals("test-token", json.get("authToken").getAsString());
        assertEquals(7, json.get("gameID").getAsInt());
        assertEquals(move, gson.fromJson(json.get("move"), ChessMove.class));
    }

    @Test
    void loadGameContainsOnlyItsPayload() {
        var json = gson.toJsonTree(
                new LoadGameMessage(new ChessGame())).getAsJsonObject();

        assertEquals("LOAD_GAME", json.get("serverMessageType").getAsString());
        assertTrue(json.has("game"));
        assertFalse(json.get("game").isJsonNull());
        assertFalse(json.has("message"));
        assertFalse(json.has("errorMessage"));
    }

    @Test
    void errorContainsOnlyItsPayload() {
        var json = gson.toJsonTree(
                new ErrorMessage("Invalid game.")).getAsJsonObject();

        assertEquals("ERROR", json.get("serverMessageType").getAsString());
        assertEquals("Error: Invalid game.", json.get("errorMessage").getAsString());
        assertFalse(json.has("game"));
        assertFalse(json.has("message"));
    }

    @Test
    void notificationContainsOnlyItsPayload() {
        var json = gson.toJsonTree(
                new NotificationMessage("Hamid joined as WHITE."))
                .getAsJsonObject();

        assertEquals("NOTIFICATION", json.get("serverMessageType").getAsString());
        assertEquals("Hamid joined as WHITE.", json.get("message").getAsString());
        assertFalse(json.has("game"));
        assertFalse(json.has("errorMessage"));
    }
}
