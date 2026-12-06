package ui;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import client.ServerMessageObserver;
import client.WebSocketCommunicator;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;
import java.io.IOException;
import java.util.HashSet;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static ui.CommandInput.*;

public class GameplayClient {
    private final int port;
    private final Scanner scanner;
    private final Runnable printPrompt;
    private final Object gameLock = new Object();
    private String authToken;
    private volatile Integer activeGameID;
    private volatile ChessGame currentGame;
    private volatile ChessGame.TeamColor playerColor;
    private WebSocketCommunicator gameSocket;
    private int connectionNumber;

    public GameplayClient(int port, Scanner scanner, Runnable printPrompt) {
        this.port = port;
        this.scanner = scanner;
        this.printPrompt = printPrompt;
    }

    public boolean isActive() {
        return activeGameID != null;
    }

    public void makeMove(String arguments)
            throws IOException, InterruptedException {

        String[] values;

        if (arguments.isBlank()) {
            values = new String[0];
        } else {
            values = arguments.trim().split("\\s+");
        }

        if (values.length != 2 && values.length != 3) {
            throw new IllegalArgumentException(
                    "Usage: move <start> <end> [QUEEN|ROOK|BISHOP|KNIGHT]");
        }

        ChessPosition start = parseSquare(values[0]);
        ChessPosition end = parseSquare(values[1]);

        ChessPiece.PieceType promotion = null;

        if (values.length == 3) {
            promotion = parsePromotion(values[2]);
        }

        Integer gameID;
        WebSocketCommunicator communicator;

        synchronized (gameLock) {
            gameID = activeGameID;
            communicator = gameSocket;

            if (gameID == null || communicator == null || currentGame == null) {
                throw new IllegalArgumentException(
                        "Join a game before making a move.");
            }

            if (playerColor == null) {
                throw new IllegalArgumentException(
                        "Observers cannot make moves.");
            }

            if (currentGame.isGameOver()) {
                throw new IllegalArgumentException("This game is over.");
            }

            ChessPiece piece = currentGame.getBoard().getPiece(start);

            boolean needsPromotion = false;

            if (piece != null
                    && piece.getPieceType() == ChessPiece.PieceType.PAWN) {

                if (piece.getTeamColor() == ChessGame.TeamColor.WHITE) {
                    needsPromotion = end.getRow() == 8;
                }
                else {
                    needsPromotion = end.getRow() == 1;
                }
            }

            if (needsPromotion && promotion == null) {
                throw new IllegalArgumentException(
                        "Choose a promotion piece. Example: move a7 a8 QUEEN");
            }

            if (!needsPromotion && promotion != null) {
                throw new IllegalArgumentException(
                        "Only specify a promotion when a pawn reaches its final row.");
            }
        }

        ChessMove move = new ChessMove(start, end, promotion);
        communicator.makeMove(authToken, gameID, move);
    }

    private void receiveGameMessage(int sourceConnection,
                                    ServerMessage message,
                                    CompletableFuture<Void> ready) {

        synchronized (gameLock) {
            if (sourceConnection != connectionNumber) {
                return;
            }

            boolean initialResponse = !ready.isDone();

            if (message instanceof LoadGameMessage loadGame) {
                ChessGame receivedGame = loadGame.getGame();

                if (receivedGame == null || receivedGame.getBoard() == null) {
                    System.out.println("\nThe server sent an unreadable board.");
                    ready.completeExceptionally(
                            new IOException("Invalid board."));
                    return;
                }

                currentGame = receivedGame;

                System.out.println();
                BoardRenderer.drawBoard(
                        currentGame.getBoard(),
                        playerColor == ChessGame.TeamColor.BLACK);

                if (initialResponse) {
                    if (playerColor == null) {
                        System.out.println("You are observing this game.");
                    }
                    else {
                        System.out.println(
                                "You are playing as " + playerColor + ".");
                    }

                    System.out.println("Type help for gameplay commands.");
                }

                ready.complete(null);
            }
            else if (message instanceof ErrorMessage error) {
                System.out.println("\n" + error.getErrorMessage());

                if (initialResponse) {
                    ready.completeExceptionally(
                            new IOException("The server rejected the connection."));
                }
            }
            else if (message instanceof NotificationMessage notification) {
                System.out.println("\n" + notification.getMessage());
            }

            if (!initialResponse) {
                printPrompt.run();
            }
        }
    }

    public void enterGame(
            String authToken, int gameID, ChessGame.TeamColor color)
            throws IOException, InterruptedException {

        this.authToken = authToken;

        CompletableFuture<Void> ready = new CompletableFuture<>();
        int thisConnection;

        synchronized (gameLock) {
            thisConnection = ++connectionNumber;
            activeGameID = gameID;
            playerColor = color;
            currentGame = null;
        }

        ServerMessageObserver observer = new ServerMessageObserver() {
            @Override
            public void notify(ServerMessage message) {
                receiveGameMessage(thisConnection, message, ready);
            }

            @Override
            public void onDisconnected() {
                synchronized (gameLock) {
                    if (thisConnection != connectionNumber) {
                        return;
                    }

                    ready.completeExceptionally(
                            new IOException("The game connection closed."));
                    resetGameState();

                    System.out.println(
                            "\nLost connection to the game. Please join or observe again.");
                    printPrompt.run();
                }
            }
        };

        try {
            gameSocket = new WebSocketCommunicator(port, observer);
            gameSocket.connect(authToken, gameID);

            ready.get(5, TimeUnit.SECONDS);
        }
        catch (ExecutionException exception) {
            closeGameConnection();
            throw new IOException(
                    "Could not enter the game.", exception.getCause());
        }
        catch (TimeoutException exception) {
            closeGameConnection();
            throw new IOException("The game took too long to load.", exception);
        }
        catch (IOException | InterruptedException exception) {
            closeGameConnection();
            throw exception;
        }
    }

    private void resetGameState() {
        connectionNumber++;
        activeGameID = null;
        currentGame = null;
        playerColor = null;
    }

    public void closeGameConnection() {
        synchronized (gameLock) {
            resetGameState();
        }

        WebSocketCommunicator previousSocket = gameSocket;
        gameSocket = null;

        if (previousSocket != null) {
            previousSocket.close();
        }
    }

    public void highlightMoves(String arguments) {
        String[] values = requireArguments(
                arguments, 1, "highlight <square>");

        ChessPosition selected = parseSquare(values[0]);

        synchronized (gameLock) {
            if (currentGame == null) {
                throw new IllegalArgumentException(
                        "Join or observe a game before highlighting moves.");
            }

            ChessPiece piece = currentGame.getBoard().getPiece(selected);

            if (piece == null) {
                throw new IllegalArgumentException(
                        "There is no piece on that square.");
            }

            var moves = currentGame.validMoves(selected);
            Set<ChessPosition> destinations = new HashSet<>();

            if (moves != null) {
                for (ChessMove move : moves) {
                    destinations.add(move.getEndPosition());
                }
            }

            BoardRenderer.drawBoard(
                    currentGame.getBoard(),
                    playerColor == ChessGame.TeamColor.BLACK,
                    selected,
                    destinations);

            if (destinations.isEmpty()) {
                System.out.println("That piece has no legal moves.");
            }
            else {
                System.out.println(
                        "Yellow: selected piece. Green: legal destinations.");
            }
        }
    }

    public void redrawBoard() {
        synchronized (gameLock) {
            if (currentGame == null) {
                System.out.println("No game board is available.");
                return;
            }

            BoardRenderer.drawBoard(
                    currentGame.getBoard(),
                    playerColor == ChessGame.TeamColor.BLACK);
        }
    }

    public void leaveGame() throws IOException, InterruptedException {
        Integer gameID = activeGameID;
        WebSocketCommunicator communicator = gameSocket;

        if (gameID == null || communicator == null) {
            System.out.println("You are not connected to a game.");
            return;
        }

        communicator.leave(authToken, gameID);
        closeGameConnection();

        System.out.println("Returned to the game menu.");
    }

    public void resign() throws IOException, InterruptedException {
        Integer gameID;
        WebSocketCommunicator communicator;
        int originalConnection;

        synchronized (gameLock) {
            gameID = activeGameID;
            communicator = gameSocket;
            originalConnection = connectionNumber;

            if (gameID == null || communicator == null || currentGame == null) {
                throw new IllegalArgumentException(
                        "Join a game before resigning.");
            }

            if (playerColor == null) {
                throw new IllegalArgumentException(
                        "Observers cannot resign.");
            }

            ChessGame.TeamColor turn = currentGame.getTeamTurn();

            if (currentGame.isGameOver()
                    || currentGame.isInCheckmate(turn)
                    || currentGame.isInStalemate(turn)) {
                throw new IllegalArgumentException(
                        "This game is already over.");
            }
        }

        System.out.print("Resign this game? Type yes to confirm: ");
        System.out.flush();

        if (!scanner.hasNextLine()) {
            System.out.println("\nResignation cancelled.");
            return;
        }

        String answer = scanner.nextLine().trim();

        if (!answer.equalsIgnoreCase("yes")) {
            System.out.println("Resignation cancelled.");
            return;
        }

        synchronized (gameLock) {
            if (originalConnection != connectionNumber) {
                throw new IllegalArgumentException(
                        "The game connection changed. Resignation cancelled.");
            }
        }

        communicator.resign(authToken, gameID);
    }

}