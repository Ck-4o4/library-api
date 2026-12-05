package library;

import java.time.LocalDateTime;

/** Plain data types returned by the service. */
public final class Models {
    private Models() {}

    public record Book(int id, String title, String author, String isbn, int totalCopies, int availableCopies) {}

    public record Member(int id, String name, String email) {}

    public record Loan(int id, int bookId, int memberId, LocalDateTime issuedAt, LocalDateTime dueAt,
                       LocalDateTime returnedAt) {}

    public record OverdueLoan(int loanId, String title, String memberName, String email, long daysOverdue) {}

    public record BookCount(String title, int timesBorrowed) {}
}
