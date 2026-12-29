package api;

/** Why connecting or logging in didn't work, in words that can be shown to the user. */
public class LoginException extends Exception {

    /** What the user has to change. */
    public enum Cause { SERVER, CREDENTIALS }

    public final Cause fault;

    public LoginException(Cause fault, String message) {
        super(message);
        this.fault = fault;
    }
}
