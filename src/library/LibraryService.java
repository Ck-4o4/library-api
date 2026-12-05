package library;

import library.Models.Book;
import library.Models.BookCount;
import library.Models.Loan;
import library.Models.Member;
import library.Models.OverdueLoan;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Library rules on top of MySQL. Every query uses PreparedStatement
 * (no string-built SQL, so no SQL injection).
 *
 * Issuing a book runs in one transaction and locks the book's row with
 * SELECT ... FOR UPDATE, so two people can never take the last copy at
 * the same time.
 */
public class LibraryService {

    public static final int MAX_ACTIVE_LOANS = 3;
    public static final int LOAN_DAYS = 14;

    private final Db db;

    public LibraryService(Db db) {
        this.db = db;
    }

    public Book addBook(String title, String author, String isbn, int copies) throws SQLException {
        if (copies < 1) throw new LibraryException(400, "copies must be at least 1");
        String sql = "INSERT INTO books (title, author, isbn, total_copies, available_copies) VALUES (?, ?, ?, ?, ?)";
        try (Connection c = db.connect();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, title);
            ps.setString(2, author);
            ps.setString(3, isbn);
            ps.setInt(4, copies);
            ps.setInt(5, copies);
            ps.executeUpdate();
            return new Book(generatedId(ps), title, author, isbn, copies, copies);
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new LibraryException(409, "a book with ISBN " + isbn + " already exists");
        }
    }

    public Member addMember(String name, String email) throws SQLException {
        try (Connection c = db.connect();
             PreparedStatement ps = c.prepareStatement("INSERT INTO members (name, email) VALUES (?, ?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, email);
            ps.executeUpdate();
            return new Member(generatedId(ps), name, email);
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new LibraryException(409, "email already registered");
        }
    }

    public List<Book> listBooks(String search) throws SQLException {
        String sql = "SELECT * FROM books WHERE title LIKE ? OR author LIKE ? ORDER BY title";
        try (Connection c = db.connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            String like = "%" + (search == null ? "" : search) + "%";
            ps.setString(1, like);
            ps.setString(2, like);
            List<Book> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(readBook(rs));
            }
            return out;
        }
    }

    public Book getBook(int id) throws SQLException {
        try (Connection c = db.connect(); PreparedStatement ps = c.prepareStatement("SELECT * FROM books WHERE id = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new LibraryException(404, "book " + id + " not found");
                return readBook(rs);
            }
        }
    }

    public Loan issueBook(int bookId, int memberId) throws SQLException {
        try (Connection c = db.connect()) {
            c.setAutoCommit(false);
            try {
                // 1. Lock the book row until commit and check stock.
                int available;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT available_copies FROM books WHERE id = ? FOR UPDATE")) {
                    ps.setInt(1, bookId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new LibraryException(404, "book " + bookId + " not found");
                        available = rs.getInt(1);
                    }
                }
                if (available == 0) throw new LibraryException(409, "no copies available");

                // 2. Lock the member row too, so one member can't pass the limit check twice at once.
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM members WHERE id = ? FOR UPDATE")) {
                    ps.setInt(1, memberId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new LibraryException(404, "member " + memberId + " not found");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM loans WHERE member_id = ? AND returned_at IS NULL")) {
                    ps.setInt(1, memberId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) >= MAX_ACTIVE_LOANS) {
                            throw new LibraryException(409, "member already has " + MAX_ACTIVE_LOANS + " books");
                        }
                    }
                }

                // 3. Record the loan and take one copy off the shelf.
                LocalDateTime now = LocalDateTime.now().withNano(0);
                LocalDateTime due = now.plusDays(LOAN_DAYS);
                int loanId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO loans (book_id, member_id, issued_at, due_at) VALUES (?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setInt(1, bookId);
                    ps.setInt(2, memberId);
                    ps.setTimestamp(3, Timestamp.valueOf(now));
                    ps.setTimestamp(4, Timestamp.valueOf(due));
                    ps.executeUpdate();
                    loanId = generatedId(ps);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE books SET available_copies = available_copies - 1 WHERE id = ?")) {
                    ps.setInt(1, bookId);
                    ps.executeUpdate();
                }
                c.commit();
                return new Loan(loanId, bookId, memberId, now, due, null);
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    public void returnBook(int loanId) throws SQLException {
        try (Connection c = db.connect()) {
            c.setAutoCommit(false);
            try {
                int bookId;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT book_id FROM loans WHERE id = ? AND returned_at IS NULL FOR UPDATE")) {
                    ps.setInt(1, loanId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new LibraryException(404, "no open loan " + loanId);
                        bookId = rs.getInt(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE loans SET returned_at = NOW() WHERE id = ?")) {
                    ps.setInt(1, loanId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE books SET available_copies = available_copies + 1 WHERE id = ?")) {
                    ps.setInt(1, bookId);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Open loans past their due date, oldest first (JOIN across all three tables). */
    public List<OverdueLoan> overdueLoans() throws SQLException {
        String sql = """
                SELECT l.id, b.title, m.name, m.email, DATEDIFF(NOW(), l.due_at) AS days
                FROM loans l
                JOIN books b   ON b.id = l.book_id
                JOIN members m ON m.id = l.member_id
                WHERE l.returned_at IS NULL AND l.due_at < NOW()
                ORDER BY l.due_at""";
        try (Connection c = db.connect(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<OverdueLoan> out = new ArrayList<>();
            while (rs.next()) {
                out.add(new OverdueLoan(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5)));
            }
            return out;
        }
    }

    /** Most borrowed books (GROUP BY + ORDER BY + LIMIT). */
    public List<BookCount> topBooks(int limit) throws SQLException {
        String sql = """
                SELECT b.title, COUNT(*) AS times
                FROM loans l JOIN books b ON b.id = l.book_id
                GROUP BY b.id, b.title
                ORDER BY times DESC, b.title
                LIMIT ?""";
        try (Connection c = db.connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, limit);
            List<BookCount> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new BookCount(rs.getString(1), rs.getInt(2)));
            }
            return out;
        }
    }

    private static Book readBook(ResultSet rs) throws SQLException {
        return new Book(rs.getInt("id"), rs.getString("title"), rs.getString("author"), rs.getString("isbn"),
                rs.getInt("total_copies"), rs.getInt("available_copies"));
    }

    private static int generatedId(PreparedStatement ps) throws SQLException {
        try (ResultSet keys = ps.getGeneratedKeys()) {
            keys.next();
            return keys.getInt(1);
        }
    }
}
