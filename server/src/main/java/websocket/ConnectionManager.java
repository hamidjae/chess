package websocket;

import io.javalin.websocket.WsContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ConnectionManager {
    private final Map<String, WsContext> connections =
            new ConcurrentHashMap<>();

    private final Map<String, Integer> gameIDs =
            new ConcurrentHashMap<>();

    public void add(WsContext context) {
        connections.put(context.sessionId(), context);
    }

    public void remove(WsContext context) {
        String sessionID = context.sessionId();

        connections.remove(sessionID);
        gameIDs.remove(sessionID);
    }

    public void joinGame(WsContext context, int gameID) {
        gameIDs.put(context.sessionId(), gameID);
    }

    public void leaveGame(WsContext context) {
        gameIDs.remove(context.sessionId());
    }

    public List<WsContext> getConnections(int gameID) {
        List<WsContext> result = new ArrayList<>();

        for (var entry : gameIDs.entrySet()) {
            if (entry.getValue().equals(gameID)) {
                WsContext connection = connections.get(entry.getKey());

                if (connection != null) {
                    result.add(connection);
                }
            }
        }

        return result;
    }

    public Integer getGameID(WsContext context) {
        return gameIDs.get(context.sessionId());
    }
}