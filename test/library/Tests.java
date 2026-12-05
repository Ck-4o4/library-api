package library;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Integration tests against a real MySQL database (uses DB_URL etc.). Wipes the tables first. */
public class Tests {

    static int passed = 0, failed = 0;
    static Db db = Db.fromEnv();
    static LibraryService svc = new LibraryService(db);

    public static void main(String[] args) throws Exception {
        db.createSchema(Path.of("schema.sql"));
        run("add and find books", Tests::addAndSearch);
        run("duplicate ISBN is rejected", Tests::duplicateIsbn);
        run("issue and return updates stock", Tests::issueReturn);
        run("member limit of 3 books", Tests::loanLimit);
        run("50 threads race for 5 copies: exactly 5 win", Tests::raceForLastCopies);
        run("overdue report joins 3 tables", Tests::overdue);
        run("top books report", Tests::topBooks);
        run("search input can't inject SQL", Tests::injection);
        run("REST API end to end", Tests::rest);
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    interface Check { void run() throws Exception; }

    static void run(String name, Check c) {
        try {
            wipe();
            c.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL " + name + ": " + t);
        }
    }

    static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    static void wipe() throws Exception {
        try (Connection c = db.connect(); Statement s = c.createStatement()) {
            s.execute("SET FOREIGN_KEY_CHECKS = 0");
            for (String t : List.of("loans", "members", "books")) s.execute("TRUNCATE TABLE " + t);
            s.execute("SET FOREIGN_KEY_CHECKS = 1");
        }
    }

    static void expectError(int status, Check c) throws Exception {
        try {
            c.run();
        } catch (LibraryException e) {
            check(e.status() == status, "expected " + status + " got " + e.status());
            return;
        }
        throw new AssertionError("expected an error " + status);
    }

    static void addAndSearch() throws Exception {
        svc.addBook("Clean Code", "Robert Martin", "9780132350884", 2);
        svc.addBook("Effective Java", "Joshua Bloch", "9780134685991", 1);
        check(svc.listBooks(null).size() == 2, "both listed");
        check(svc.listBooks("bloch").size() == 1, "search by author");
    }

    static void duplicateIsbn() throws Exception {
        svc.addBook("A", "X", "111", 1);
        expectError(409, () -> svc.addBook("B", "Y", "111", 1));
    }

    static void issueReturn() throws Exception {
        var book = svc.addBook("Clean Code", "Robert Martin", "222", 1);
        var m = svc.addMember("Asha", "asha@example.com");
        var loan = svc.issueBook(book.id(), m.id());
        check(svc.getBook(book.id()).availableCopies() == 0, "copy taken");
        expectError(409, () -> svc.issueBook(book.id(), m.id()));
        svc.returnBook(loan.id());
        check(svc.getBook(book.id()).availableCopies() == 1, "copy back");
        expectError(404, () -> svc.returnBook(loan.id()));
    }

    static void loanLimit() throws Exception {
        var m = svc.addMember("Ravi", "ravi@example.com");
        for (int i = 0; i < 3; i++) svc.issueBook(svc.addBook("B" + i, "A", "isbn" + i, 1).id(), m.id());
        var fourth = svc.addBook("B4", "A", "isbn4", 1);
        expectError(409, () -> svc.issueBook(fourth.id(), m.id()));
    }

    static void raceForLastCopies() throws Exception {
        var book = svc.addBook("Popular", "A", "333", 5);
        List<Integer> members = new ArrayList<>();
        for (int i = 0; i < 50; i++) members.add(svc.addMember("M" + i, "m" + i + "@example.com").id());
        AtomicInteger wins = new AtomicInteger(), soldOut = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(50);
        List<Future<?>> fs = new ArrayList<>();
        for (int id : members) {
            fs.add(pool.submit(() -> {
                try {
                    svc.issueBook(book.id(), id);
                    wins.incrementAndGet();
                } catch (LibraryException e) {
                    soldOut.incrementAndGet();
                }
                return null;
            }));
        }
        for (Future<?> f : fs) f.get();
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        check(wins.get() == 5, "exactly 5 loans, got " + wins.get());
        check(soldOut.get() == 45, "45 told no copies, got " + soldOut.get());
        check(svc.getBook(book.id()).availableCopies() == 0, "stock is 0, never negative");
    }

    static void overdue() throws Exception {
        var book = svc.addBook("Old", "A", "444", 2);
        var m = svc.addMember("Late", "late@example.com");
        var late = svc.issueBook(book.id(), m.id());
        svc.issueBook(book.id(), svc.addMember("OnTime", "ok@example.com").id());
        try (Connection c = db.connect(); Statement s = c.createStatement()) {
            s.execute("UPDATE loans SET due_at = NOW() - INTERVAL 5 DAY WHERE id = " + late.id());
        }
        var list = svc.overdueLoans();
        check(list.size() == 1, "one overdue loan");
        check(list.get(0).memberName().equals("Late") && list.get(0).daysOverdue() >= 5, "right member, 5+ days");
    }

    static void topBooks() throws Exception {
        var a = svc.addBook("A", "X", "a1", 5);
        var b = svc.addBook("B", "X", "b1", 5);
        for (int i = 0; i < 3; i++) {
            var m = svc.addMember("U" + i, "u" + i + "@example.com");
            svc.issueBook(a.id(), m.id());
            if (i == 0) svc.issueBook(b.id(), m.id());
        }
        var top = svc.topBooks(10);
        check(top.get(0).title().equals("A") && top.get(0).timesBorrowed() == 3, "A first with 3");
        check(top.get(1).timesBorrowed() == 1, "B second with 1");
    }

    static void injection() throws Exception {
        svc.addBook("Safe", "A", "555", 1);
        check(svc.listBooks("' OR '1'='1").isEmpty(), "treated as plain text");
        svc.listBooks("x'; DROP TABLE books; --");
        check(svc.listBooks(null).size() == 1, "table still there");
    }

    static void rest() throws Exception {
        ApiServer api = new ApiServer(svc, 0);
        api.start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://localhost:" + api.port();
            var r = post(http, base + "/books", "{\"title\":\"Clean Code\",\"author\":\"Robert Martin\",\"isbn\":\"666\",\"copies\":1}");
            check(r.statusCode() == 201 && r.body().contains("\"availableCopies\":1"), "create book: " + r.body());
            r = post(http, base + "/members", "{\"name\":\"Chirag\",\"email\":\"c@example.com\"}");
            check(r.statusCode() == 201, "create member");
            r = post(http, base + "/loans", "{\"bookId\":1,\"memberId\":1}");
            check(r.statusCode() == 201 && r.body().contains("\"id\":1"), "issue: " + r.body());
            r = post(http, base + "/loans", "{\"bookId\":1,\"memberId\":1}");
            check(r.statusCode() == 409, "second issue refused: " + r.statusCode());
            r = post(http, base + "/loans/1/return", "");
            check(r.statusCode() == 200, "return");
            r = http.send(HttpRequest.newBuilder(URI.create(base + "/books?q=clean")).build(),
                    HttpResponse.BodyHandlers.ofString());
            check(r.statusCode() == 200 && r.body().contains("Clean Code"), "search: " + r.body());
            r = post(http, base + "/books", "{\"title\":\"No ISBN\"}");
            check(r.statusCode() == 400, "missing field gives 400");
        } finally {
            api.stop();
        }
    }

    static HttpResponse<String> post(HttpClient http, String url, String json) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
