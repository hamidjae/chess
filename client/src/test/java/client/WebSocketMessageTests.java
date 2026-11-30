package client;

import chess.ChessMove;
import chess.ChessPosition;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import websocket.commands.MakeMoveCommand;
import static org.junit.jupiter.api.Assertions.assertEquals;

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

}
