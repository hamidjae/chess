package websocket.messages;

public class ErrorMessage extends ServerMessage{
    private final String errorMessage;

    public ErrorMessage(String description){
        super(ServerMessageType.ERROR);
        this.errorMessage = "Error: " + description;
    }

    public String getErrorMessage(){
        return errorMessage;
    }
}
