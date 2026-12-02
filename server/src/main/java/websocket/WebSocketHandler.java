package websocket;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsContext;
import io.javalin.websocket.WsMessageContext;
import model.AuthData;
import model.GameData;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

public class WebSocketHandler {
    private final ConnectionManager connections = new ConnectionManager();
    private final Gson gson = new Gson();

    private final AuthDAO authDAO;
    private final GameDAO gameDAO;

    public WebSocketHandler(AuthDAO authDAO, GameDAO gameDAO) {
        this.authDAO = authDAO;
        this.gameDAO = gameDAO;
    }

    public void onConnect(WsConnectContext context) {
        connections.add(context);
    }

    public synchronized void onMessage(WsMessageContext context) {
        try {
            UserGameCommand command = gson.fromJson(
                    context.message(), UserGameCommand.class);

            if (command == null || command.getCommandType() == null) {
                sendError(context, "Invalid command.");
                return;
            }

            switch (command.getCommandType()) {
                case CONNECT -> connect(context, command);
                default -> sendError(
                        context, "This command is not implemented yet.");
            }
        } catch (JsonParseException exception) {
            sendError(context, "Invalid command format.");
        } catch (DataAccessException exception) {
            sendError(context, "Could not access the stored game data.");
        }
    }

    public void onClose(WsCloseContext context) {
        connections.remove(context);
    }

    private void connect(WsMessageContext context, UserGameCommand command)
            throws DataAccessException {

        String authToken = command.getAuthToken();

        if (authToken == null || authToken.isBlank()) {
            sendError(context, "You must log in before connecting.");
            return;
        }

        AuthData auth = authDAO.getAuth(authToken);

        if (auth == null) {
            sendError(context, "Session is no longer valid.");
            return;
        }

        Integer gameID = command.getGameID();

        if (gameID == null) {
            sendError(context, "Please provide a game.");
            return;
        }

        GameData game = gameDAO.getGame(gameID);

        if (game == null) {
            sendError(context, "That game does not exist.");
            return;
        }

        connections.joinGame(context, gameID);

        boolean delivered = send(
                context, new LoadGameMessage(game.game()));

        if (!delivered) {
            return;
        }

        String message = createJoinMessage(auth.username(), game);

        broadcast(gameID, new NotificationMessage(message),
                context.sessionId());
    }

    private String createJoinMessage(String username, GameData game) {
        if (username.equals(game.whiteUsername())) {
            return username + " joined as WHITE.";
        }

        if (username.equals(game.blackUsername())) {
            return username + " joined as BLACK.";
        }

        return username + " joined as an observer.";
    }

    private void sendError(WsContext context, String description) {
        send(context, new ErrorMessage(description));
    }

    private boolean send(WsContext context, ServerMessage message) {
        try {
            context.send(gson.toJson(message));
            return true;
        }
        catch (Exception exception) {
            connections.remove(context);
            return false;
        }
    }

    private void broadcast(
            int gameID, ServerMessage message, String excludedSessionID) {

        for (WsContext connection : connections.getConnections(gameID)) {
            if (!connection.sessionId().equals(excludedSessionID)) {
                send(connection, message);
            }
        }
    }
}