package library;

/** A business rule was broken (no copies left, loan limit, not found). Maps to HTTP 4xx. */
public class LibraryException extends RuntimeException {
    private final int status;

    public LibraryException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
