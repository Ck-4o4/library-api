package library;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** Opens connections and creates the tables from schema.sql. */
public class Db {

    private final String url, user, password;

    public Db(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    public Connection connect() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    public void createSchema(Path schemaFile) throws Exception {
        String sql = Files.readString(schemaFile);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String stmt : sql.split(";")) {
                String clean = stmt.replaceAll("(?m)^--.*$", "").trim();
                if (!clean.isEmpty()) s.execute(clean);
            }
        }
    }

    /** Settings come from environment variables, with local defaults. */
    public static Db fromEnv() {
        return new Db(
                env("DB_URL", "jdbc:mysql://localhost:3306/library"),
                env("DB_USER", "library"),
                env("DB_PASSWORD", "library"));
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isEmpty() ? def : v;
    }
}
