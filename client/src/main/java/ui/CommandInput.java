package ui;

import chess.ChessPiece;
import chess.ChessPosition;

public final class CommandInput {
    private CommandInput() {
    }

    public static String[] requireArguments(
            String arguments, int expectedCount, String usage) {

        String[] values;

        if (arguments.isBlank()) {
            values = new String[0];
        }
        else {
            values = arguments.trim().split("\\s+");
        }

        if (values.length != expectedCount) {
            throw new IllegalArgumentException("Usage: " + usage);
        }

        return values;
    }

    public static ChessPosition parseSquare(String square) {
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

        return new ChessPosition(
                rowDigit - '0', columnLetter - 'a' + 1);
    }

    public static ChessPiece.PieceType parsePromotion(String choice) {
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
}