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
import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import chess.InvalidMoveException;
import websocket.commands.MakeMoveCommand;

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

                case MAKE_MOVE -> {
                    MakeMoveCommand moveCommand = gson.fromJson(
                            context.message(), MakeMoveCommand.class);

                    makeMove(context, moveCommand);
                }

                case LEAVE -> leave(context, command);
                case RESIGN -> resign(context, command);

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

    private void makeMove(WsMessageContext context, MakeMoveCommand command)
            throws DataAccessException {

        String authToken = command.getAuthToken();

        if (authToken == null || authToken.isBlank()) {
            sendError(context, "You must log in before making a move.");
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

        if (!gameID.equals(connections.getGameID(context))) {
            sendError(context, "Connect to this game before making a move.");
            return;
        }

        GameData storedGame = gameDAO.getGame(gameID);

        if (storedGame == null) {
            sendError(context, "That game does not exist.");
            return;
        }

        ChessGame.TeamColor playerColor =
                getPlayerColor(auth.username(), storedGame);

        if (playerColor == null) {
            sendError(context, "Observers cannot make moves.");
            return;
        }

        ChessGame game = gson.fromJson(
                gson.toJson(storedGame.game()), ChessGame.class);

        ChessGame.TeamColor currentTurn = game.getTeamTurn();

        if (game.isGameOver()
                || game.isInCheckmate(currentTurn)
                || game.isInStalemate(currentTurn)) {
            sendError(context, "This game is over.");
            return;
        }

        if (playerColor != currentTurn) {
            sendError(context, "It is not your turn.");
            return;
        }

        ChessMove move = command.getMove();

        if (!validateMovingPiece(context, game, move, playerColor)) {
            return;
        }

        try {
            game.makeMove(move);
        }
        catch (InvalidMoveException exception) {
            sendError(context, "That move is not legal.");
            return;
        }

        GameData updatedGame = new GameData(
                storedGame.gameID(),
                storedGame.whiteUsername(),
                storedGame.blackUsername(),
                storedGame.gameName(),
                game);

        gameDAO.updateGame(updatedGame);

        broadcast(gameID, new LoadGameMessage(game), null);

        String description = auth.username()
                + " moved from " + squareName(move.getStartPosition())
                + " to " + squareName(move.getEndPosition());

        if (move.getPromotionPiece() != null) {
            description += " and promoted to " + move.getPromotionPiece();
        }

        broadcast(
                gameID,
                new NotificationMessage(description + "."),
                context.sessionId());
        announceGameStatus(updatedGame);
    }

    private boolean validateMovingPiece(
            WsMessageContext context,
            ChessGame game,
            ChessMove move,
            ChessGame.TeamColor playerColor) {

        if (move == null
                || !isValidPosition(move.getStartPosition())
                || !isValidPosition(move.getEndPosition())) {
            sendError(context, "Please provide valid starting and ending squares.");
            return false;
        }

        ChessPiece piece = game.getBoard().getPiece(move.getStartPosition());

        if (piece == null) {
            sendError(context, "There is no piece on that square.");
            return false;
        }

        if (piece.getTeamColor() != playerColor) {
            sendError(context, "You can only move your own pieces.");
            return false;
        }

        return true;
    }

    private void resign(WsMessageContext context, UserGameCommand command)
            throws DataAccessException {

        String authToken = command.getAuthToken();

        if (authToken == null || authToken.isBlank()) {
            sendError(context, "You must log in before resigning.");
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

        if (!gameID.equals(connections.getGameID(context))) {
            sendError(context, "You are not connected to this game.");
            return;
        }

        GameData storedGame = gameDAO.getGame(gameID);

        if (storedGame == null) {
            sendError(context, "That game does not exist.");
            return;
        }

        ChessGame.TeamColor playerColor =
                getPlayerColor(auth.username(), storedGame);

        if (playerColor == null) {
            sendError(context, "Observers cannot resign.");
            return;
        }

        ChessGame game = gson.fromJson(
                gson.toJson(storedGame.game()), ChessGame.class);

        ChessGame.TeamColor currentTurn = game.getTeamTurn();

        if (game.isGameOver()
                || game.isInCheckmate(currentTurn)
                || game.isInStalemate(currentTurn)) {
            sendError(context, "This game is already over.");
            return;
        }

        game.endGame();

        GameData updatedGame = new GameData(
                storedGame.gameID(),
                storedGame.whiteUsername(),
                storedGame.blackUsername(),
                storedGame.gameName(),
                game);

        gameDAO.updateGame(updatedGame);

        String message = auth.username()
                + " (" + playerColor + ") resigned. Game over.";

        broadcast(
                gameID,
                new NotificationMessage(message),
                null);
    }

    private void leave(WsMessageContext context, UserGameCommand command)
            throws DataAccessException {

        String authToken = command.getAuthToken();

        if (authToken == null || authToken.isBlank()) {
            sendError(context, "You must log in before leaving a game.");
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

        if (!gameID.equals(connections.getGameID(context))) {
            sendError(context, "You are not connected to this game.");
            return;
        }

        GameData game = gameDAO.getGame(gameID);

        if (game == null) {
            sendError(context, "That game does not exist.");
            return;
        }

        String username = auth.username();
        String whiteUsername = game.whiteUsername();
        String blackUsername = game.blackUsername();

        boolean isPlayer = false;

        if (username.equals(whiteUsername)) {
            whiteUsername = null;
            isPlayer = true;
        }

        if (username.equals(blackUsername)) {
            blackUsername = null;
            isPlayer = true;
        }

        if (isPlayer) {
            GameData updatedGame = new GameData(
                    game.gameID(),
                    whiteUsername,
                    blackUsername,
                    game.gameName(),
                    game.game());

            gameDAO.updateGame(updatedGame);
        }

        connections.leaveGame(context);

        broadcast(
                gameID,
                new NotificationMessage(username + " left the game."),
                context.sessionId());
    }

    private ChessGame.TeamColor getPlayerColor(
            String username, GameData game) {

        if (username.equals(game.whiteUsername())) {
            return ChessGame.TeamColor.WHITE;
        }

        if (username.equals(game.blackUsername())) {
            return ChessGame.TeamColor.BLACK;
        }

        return null;
    }

    private boolean isValidPosition(ChessPosition position) {
        if (position == null) {
            return false;
        }

        return position.getRow() >= 1
                && position.getRow() <= 8
                && position.getColumn() >= 1
                && position.getColumn() <= 8;
    }

    private String squareName(ChessPosition position) {
        char column = (char) ('a' + position.getColumn() - 1);

        return "" + column + position.getRow();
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

    private void announceGameStatus(GameData updatedGame) {
        ChessGame game = updatedGame.game();
        ChessGame.TeamColor nextTurn = game.getTeamTurn();
        String playerName;
        String color;

        if (nextTurn == ChessGame.TeamColor.WHITE) {
            playerName = updatedGame.whiteUsername();
            color = "WHITE";
        }
        else {
            playerName = updatedGame.blackUsername();
            color = "BLACK";
        }

        String playerDescription = color;

        if (playerName != null) {
            playerDescription = playerName + " (" + color + ")";
        }

        String message;

        if (game.isInCheckmate(nextTurn)) {
            message = playerDescription + " is in checkmate. Game over.";
        }
        else if (game.isInStalemate(nextTurn)) {
            message = "Stalemate. The game ends in a draw.";
        }
        else if (game.isInCheck(nextTurn)) {
            message = playerDescription + " is in check.";
        }
        else {
            return;
        }

        broadcast(updatedGame.gameID(),
                new NotificationMessage(message),
                null);
    }
}