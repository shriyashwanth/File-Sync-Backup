package com.backup;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** Opens JDBC connections and creates the schema on first run. */
public final class Database {
    private static final String URL = "jdbc:sqlite:backup.db";

    private Database() {}

    /** A fresh connection per operation keeps the code thread-safe. */
    public static Connection connect() throws SQLException {
        Connection c = DriverManager.getConnection(URL);
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("PRAGMA busy_timeout = 5000");   // wait instead of failing when another thread writes
        }
        return c;
    }

    public static void init() throws Exception {
        String sql;
        try (InputStream in = Database.class.getResourceAsStream("/schema.sql")) {
            if (in == null) throw new IllegalStateException("schema.sql not found on classpath");
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.execute("PRAGMA journal_mode = WAL");
            for (String stmt : sql.replaceAll("(?m)--.*$", "").split(";")) {
    String s = stmt.trim();
    if (!s.isEmpty()) st.execute(s);
}
        }
    }
}
