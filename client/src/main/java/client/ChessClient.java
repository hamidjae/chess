package ui;

import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;
import client.ServerFacade;
import java.io.IOException;
import chess.ChessGame;
import client.ServerMessageObserver;
import client.WebSocketCommunicator;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import java.util.HashSet;
import java.util.Set;

public class ChessClient {
    private final List<Integer> gameIDs = new ArrayList<>();
    private final Scanner scanner = new Scanner(System.in);
    private boolean running = true;

    private final ServerFacade facade;
    private String authToken;
    private final int port;
    private final Object gameLock = new Object();
    private volatile Integer activeGameID;
    private volatile ChessGame currentGame;
    private volatile ChessGame.TeamColor playerColor;
    private WebSocketCommunicator gameSocket;
    private int connectionNumber;

    public ChessClient(int port) {
        this.port = port;
        facade = new ServerFacade(port);
    }

    private ChessPosition parseSquare(String square) {
        if (square.length() != 2) {
            throw new IllegalArgumentException(
                    "Enter a square such as e2 or a8.");
        }

        char columnLetter = Character.toLowerCase(square.charAt(0));
        char rowDigit = square.charAt(1);

        if (columnLetter < 'a' || columnLetter > 'h'
                || rowDigit < '1' || rowDigit > '8') {
            throw new IllegalArgumentException(
                    "Squares must be between a1 and h8.");
        }

        int column = columnLetter - 'a' + 1;
        int row = rowDigit - '0';

        return new ChessPosition(row, column);
    }

    private ChessPiece.PieceType parsePromotion(String choice) {
        if (choice.equalsIgnoreCase("QUEEN")) {
            return ChessPiece.PieceType.QUEEN;
        }

        if (choice.equalsIgnoreCase("ROOK")) {
            return ChessPiece.PieceType.ROOK;
        }

        if (choice.equalsIgnoreCase("BISHOP")) {
            return ChessPiece.PieceType.BISHOP;
        }

        if (choice.equalsIgnoreCase("KNIGHT")) {
            return ChessPiece.PieceType.KNIGHT;
        }

        throw new IllegalArgumentException(
                "Promote to QUEEN, ROOK, BISHOP, or KNIGHT.");
    }

    private void makeMove(String arguments)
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

    private void printPrompt() {
        if (authToken == null) {
            System.out.print("[LOGGED_OUT] >>> ");
        } else if (activeGameID != null) {
            System.out.print("[IN_GAME] >>> ");
        } else {
            System.out.print("[LOGGED_IN] >>> ");
        }

        System.out.flush();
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
                printPrompt();
            }
        }
    }

    private void enterGame(int gameID, ChessGame.TeamColor color)
            throws IOException, InterruptedException {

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
                    printPrompt();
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

    private void closeGameConnection() {
        synchronized (gameLock) {
            resetGameState();
        }

        WebSocketCommunicator previousSocket = gameSocket;
        gameSocket = null;

        if (previousSocket != null) {
            previousSocket.close();
        }
    }

    private void printRequestError(IOException exception) {
        String message = exception.getMessage();

        if (message == null) {
            System.out.println("Could not communicate with the server.");
            return;
        }

        switch (message) {
            case "Username already taken.",
                 "Could not register the user.",
                 "The username doesn't exist or the password is wrong",
                 "Could not login the user.",
                 "Session is no longer valid.",
                 "Could not log out the user.",
                 "Please provide a game name.",
                 "Could not create the game.",
                 "Could not list the games.",
                 "Invalid game or player color.",
                 "That color is already taken.",
                 "Could not join the game.",
                 "Could not connect to the game server.",
                 "Could not enter the game.",
                 "The game took too long to load.",
                 "The game connection is closed.",
                 "Could not send the game command."

                    -> System.out.println(message);
            default -> System.out.println(
                    "Could not communicate with the server. Please try again.");
        }
    }

    public void run() {
        System.out.println("Welcome to 240 Chess!");
        System.out.println("Type help to see your commands.");

        while (running) {
            synchronized (gameLock) {
                printPrompt();
            }

            if (!scanner.hasNextLine()) {
                break;
            }

            String input = scanner.nextLine().trim();

            if (input.isEmpty()) {
                continue;
            }

            try {
                handleCommand(input);
            }
            catch (IllegalArgumentException exception) {
                System.out.println(exception.getMessage());
            }
            catch (ConnectException exception) {
                System.out.println(
                        "Cannot connect to the server. Make sure it is running.");
            }
            catch (HttpTimeoutException exception) {
                System.out.println("The server took too long to respond. Try again.");
            }
            catch (IOException exception) {
                printRequestError(exception);
            }
            catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                System.out.println("The client was interrupted.");
                running = false;
            }
            catch (RuntimeException exception) {
                System.out.println("Could not complete that command. Please try again.");
            }
        }

        closeGameConnection();
        System.out.println("Goodbye!");
    }

    private String[] requireArguments(
            String arguments, int expectedCount, String usage) {
        String[] values;

        if (arguments.isBlank()) {
            values = new String[0];
        }
        else {
            values = arguments.split("\\s+");
        }

        if (values.length != expectedCount) {
            throw new IllegalArgumentException("Usage: " + usage);
        }

        return values;
    }

    private void requireLoggedOut() {
        if (authToken != null) {
            throw new IllegalArgumentException(
                    "You are already logged in.");
        }
    }

    private void register(String arguments)
            throws IOException, InterruptedException {
        requireLoggedOut();

        String[] values = requireArguments(
                arguments, 3, "register <username> <password> <email>");

        var result = facade.register(values[0], values[1], values[2]);
        authToken = result.authToken();
        gameIDs.clear();

        System.out.println("Logged in as " + result.username() + ".");
    }

    private void login(String arguments)
            throws IOException, InterruptedException {
        requireLoggedOut();

        String[] values = requireArguments(
                arguments, 2, "login <username> <password>");

        var result = facade.login(values[0], values[1]);
        authToken = result.authToken();
        gameIDs.clear();

        System.out.println("Logged in as " + result.username() + ".");
    }

    private void handlePrelogin(String command, String arguments)
            throws IOException, InterruptedException {
        switch (command) {
            case "register" -> register(arguments);
            case "login" -> login(arguments);
            default -> System.out.println(
                    "Please log in or register. Type help for commands.");
        }
    }

    private void createGame(String arguments)
            throws IOException, InterruptedException {
        if (arguments.isBlank()) {
            throw new IllegalArgumentException("Usage: create <game name>");
        }

        facade.createGame(authToken, arguments);

        System.out.println("Created \"" + arguments + "\".");
        System.out.println("Type list to find it, then join to choose a color.");
    }

    private void listGames() throws IOException, InterruptedException {
        var result = facade.listGames(authToken);
        gameIDs.clear();

        if (result.games().isEmpty()) {
            System.out.println("No games available. Use create to make one.");
            return;
        }

        for (var game : result.games()) {
            gameIDs.add(game.gameID());
            int listNumber = gameIDs.size();

            System.out.printf(
                    "%d. %s | White: %s | Black: %s%n",
                    listNumber,
                    game.gameName(),
                    playerName(game.whiteUsername()),
                    playerName(game.blackUsername()));
        }
    }

    private String playerName(String username) {
        if (username == null) {
            return "Open";
        }

        return username;
    }

    private int findGameID(String selection) {
        if (gameIDs.isEmpty()) {
            throw new IllegalArgumentException(
                    "Type list first to see the available games.");
        }

        int number;

        try {
            number = Integer.parseInt(selection);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(
                    "Enter a game number from the list.");
        }

        if (number < 1 || number > gameIDs.size()) {
            throw new IllegalArgumentException(
                    "Choose a game number between 1 and " + gameIDs.size() + ".");
        }

        return gameIDs.get(number - 1);
    }

    private void joinGame(String arguments)
            throws IOException, InterruptedException {

        String[] values = requireArguments(
                arguments, 2, "join <game number> <WHITE|BLACK>");

        int gameID = findGameID(values[0]);
        ChessGame.TeamColor color;

        if (values[1].equalsIgnoreCase("WHITE")) {
            color = ChessGame.TeamColor.WHITE;
        }
        else if (values[1].equalsIgnoreCase("BLACK")) {
            color = ChessGame.TeamColor.BLACK;
        }
        else {
            throw new IllegalArgumentException("Choose WHITE or BLACK.");
        }

        facade.joinGame(authToken, color.name(), gameID);
        enterGame(gameID, color);
    }

    private void observeGame(String arguments)
            throws IOException, InterruptedException {

        String[] values = requireArguments(
                arguments, 1, "observe <game number>");

        int gameID = findGameID(values[0]);
        enterGame(gameID, null);
    }

    private void handleGameplay(String command, String arguments)
            throws IOException, InterruptedException {

        switch (command) {
            case "move" -> makeMove(arguments);

            case "redraw" -> {
                requireArguments(arguments, 0, "redraw");
                redrawBoard();
            }

            case "highlight" -> highlightMoves(arguments);

            case "leave" -> {
                requireArguments(arguments, 0, "leave");
                leaveGame();
            }

            case "resign" -> {
                requireArguments(arguments, 0, "resign");
                resign();
            }

            default -> System.out.println(
                    "Unknown gameplay command. Type help for available commands.");
        }
    }

    private void highlightMoves(String arguments) {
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

    private void redrawBoard() {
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

    private void leaveGame() throws IOException, InterruptedException {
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

    private void resign() throws IOException, InterruptedException {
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

    private void handlePostlogin(String command, String arguments)
            throws IOException, InterruptedException {
        switch (command) {
            case "create" -> createGame(arguments);
            case "join", "play" -> joinGame(arguments);
            case "observe" -> observeGame(arguments);
            case "list" -> {
                requireArguments(arguments, 0, "list");
                listGames();
            }
            case "logout" -> {
                requireArguments(arguments, 0, "logout");
                logout();
            }

            default -> System.out.println(
                    "Unknown command. Type help for available commands.");
        }
    }

    private void logout() throws IOException, InterruptedException {
        try {
            facade.logout(authToken);
        }
        catch (IOException exception) {
            if (!"Session is no longer valid.".equals(exception.getMessage())) {
                throw exception;
            }
        }

        authToken = null;
        gameIDs.clear();
        System.out.println("Logged out.");
    }

    private void handleCommand(String input)
            throws IOException, InterruptedException {

        String[] parts = input.split("\\s+", 2);
        String command = parts[0].toLowerCase();
        String arguments = "";

        if (parts.length == 2) {
            arguments = parts[1].trim();
        }

        if (command.equals("help")) {
            requireArguments(arguments, 0, "help");
            printHelp();
        }

        else if (command.equals("quit")) {
            requireArguments(arguments, 0, "quit");
            quit();
        }

        else if (authToken == null) {
            handlePrelogin(command, arguments);
        }
        else if (activeGameID != null) {
            handleGameplay(command, arguments);
        }
        else {
            handlePostlogin(command, arguments);
        }
    }

    private void quit() {
        try {
            if (activeGameID != null) {
                leaveGame();
            }
        } catch (IOException exception) {
            System.out.println(
                    "Could not confirm leaving with the server. Closing the client.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            running = false;
            closeGameConnection();
        }
    }

    private void printHelp() {
        if (authToken == null) {
            System.out.println("""
                register <username> <password> <email> - Create an account
                login <username> <password>            - Log in
                help                                   - Show commands
                quit                                   - Exit
                """);
        }

        else if (activeGameID != null) {
            System.out.println("""
            move <start> <end> [promotion] - Move a piece
              Example: move e2 e4
              Promotion: QUEEN, ROOK, BISHOP, or KNIGHT
            redraw - Draw the current board
            highlight <square> - Highlight a piece's legal moves
            resign - Resign after confirmation
            leave  - Leave the game and return to the menu
            help   - Show gameplay commands
            quit   - Leave the game and exit
            
            """);
        }

        else {
            System.out.println("""
            create <game name>               - Create a game
            list                             - List available games
            join <game number> <WHITE|BLACK> - Join a game
            observe <game number>            - View a game
            logout                           - Log out
            help                             - Show commands
            quit                             - Exit
            """);
        }
    }
}