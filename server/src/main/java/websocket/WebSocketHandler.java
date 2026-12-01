package websocket;

import com.google.gson.Gson;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsMessageContext;
import websocket.messages.ErrorMessage;

public class WebSocketHandler {
    private final ConnectionManager connections = new ConnectionManager();
    private final Gson gson = new Gson();

    public void onConnect(WsConnectContext context) {
        connections.add(context);
    }

    public void onMessage(WsMessageContext context) {
        ErrorMessage error = new ErrorMessage(
                "Game commands are not implemented yet.");

        context.send(gson.toJson(error));
    }

    public void onClose(WsCloseContext context) {
        connections.remove(context);
    }
}