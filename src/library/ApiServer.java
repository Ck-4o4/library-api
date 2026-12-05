package library;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * REST API (JDK's built-in HttpServer, no framework):
 *   GET  /books?q=term            list or search books
 *   GET  /books/{id}              one book
 *   POST /books                   {"title","author","isbn","copies"}
 *   POST /members                 {"name","email"}
 *   POST /loans                   {"bookId","memberId"}   issue a book
 *   POST /loans/{id}/return       return a book
 *   GET  /reports/overdue         overdue loans
 *   GET  /reports/top-books       most borrowed books
 */
public class ApiServer {

    private static final Pattern BOOK_ID = Pattern.compile("^/books/(\\d+)$");
    private static final Pattern RETURN = Pattern.compile("^/loans/(\\d+)/return$");

    private final LibraryService service;
    private final HttpServer http;

    public ApiServer(LibraryService service, int port) throws IOException {
        this.service = service;
        this.http = HttpServer.create(new InetSocketAddress(port), 0);
        http.setExecutor(Executors.newFixedThreadPool(16));
        http.createContext("/", this::route);
    }

    public void start() {
        http.start();
    }

    public void stop() {
        http.stop(0);
    }

    public int port() {
        return http.getAddress().getPort();
    }

    private void route(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        try {
            Matcher m;
            if (method.equals("GET") && path.equals("/books")) {
                send(ex, 200, service.listBooks(queryParam(ex, "q")));
            } else if (method.equals("GET") && (m = BOOK_ID.matcher(path)).matches()) {
                send(ex, 200, service.getBook(Integer.parseInt(m.group(1))));
            } else if (method.equals("POST") && path.equals("/books")) {
                Map<String, String> b = body(ex);
                send(ex, 201, service.addBook(required(b, "title"), required(b, "author"),
                        required(b, "isbn"), Integer.parseInt(required(b, "copies"))));
            } else if (method.equals("POST") && path.equals("/members")) {
                Map<String, String> b = body(ex);
                send(ex, 201, service.addMember(required(b, "name"), required(b, "email")));
            } else if (method.equals("POST") && path.equals("/loans")) {
                Map<String, String> b = body(ex);
                send(ex, 201, service.issueBook(Integer.parseInt(required(b, "bookId")),
                        Integer.parseInt(required(b, "memberId"))));
            } else if (method.equals("POST") && (m = RETURN.matcher(path)).matches()) {
                service.returnBook(Integer.parseInt(m.group(1)));
                send(ex, 200, Map.of("returned", true));
            } else if (method.equals("GET") && path.equals("/reports/overdue")) {
                send(ex, 200, service.overdueLoans());
            } else if (method.equals("GET") && path.equals("/reports/top-books")) {
                send(ex, 200, service.topBooks(10));
            } else {
                send(ex, 404, Map.of("error", "no route for " + method + " " + path));
            }
        } catch (LibraryException e) {
            send(ex, e.status(), Map.of("error", e.getMessage()));
        } catch (NumberFormatException e) {
            send(ex, 400, Map.of("error", "expected a number"));
        } catch (Exception e) {
            e.printStackTrace();
            send(ex, 500, Map.of("error", "internal error"));
        }
    }

    private static Map<String, String> body(HttpExchange ex) throws IOException {
        return Json.readFlat(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static String required(Map<String, String> b, String field) {
        String v = b.get(field);
        if (v == null || v.isBlank()) throw new LibraryException(400, "missing field: " + field);
        return v;
    }

    private static String queryParam(HttpExchange ex, String name) {
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return null;
        for (String pair : q.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv[0].equals(name) && kv.length == 2) return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
        }
        return null;
    }

    private static void send(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    public static void main(String[] args) throws Exception {
        Db db = Db.fromEnv();
        db.createSchema(Path.of("schema.sql"));
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        new ApiServer(new LibraryService(db), port).start();
        System.out.println("Library API on http://localhost:" + port);
    }
}
