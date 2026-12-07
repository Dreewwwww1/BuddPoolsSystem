import java.lang.reflect.Field;
import java.sql.*;
import java.util.*;

/** Saves/loads the in-memory Db to a SQLite file through JDBC. Needs the sqlite-jdbc jar on the classpath. */
class SqlitePersistence {
    private final Connection conn;

    private SqlitePersistence(Connection c) { this.conn = c; }

    static boolean driverAvailable() {
        try { Class.forName("org.sqlite.JDBC"); return true; } catch (ClassNotFoundException e) { return false; }
    }

    /** Returns null when the SQLite driver is not on the classpath. */
    static SqlitePersistence open(String path) {
        if (!driverAvailable()) return null;
        try {
            Connection c = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement st = c.createStatement()) { st.execute("PRAGMA foreign_keys = ON"); }
            return new SqlitePersistence(c);
        } catch (SQLException e) { throw new IllegalStateException("Cannot open database: " + e.getMessage(), e); }
    }

    boolean hasTables() {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='EMPLOYEE'")) {
            return rs.next();
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    void createSchema() {
        try (Statement st = conn.createStatement()) {
            for (String ddl : Schema.DDL) st.execute(ddl);
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    void load(Db db) {
        try {
            for (Class<?> c : Db.TABLES) {
                List<Field> cols = Db.columns(c);
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT * FROM " + Db.tableName(c))) {
                    while (rs.next()) {
                        Object row = c.getDeclaredConstructor().newInstance();
                        for (Field f : cols) readField(rs, f, row);
                        db.insert(row);
                    }
                }
            }
        } catch (SQLException | ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    void save(Db db) {
        try {
            conn.setAutoCommit(false);
            try {
                try (Statement st = conn.createStatement()) {
                    for (int i = Db.TABLES.length - 1; i >= 0; i--) st.execute("DELETE FROM " + Db.tableName(Db.TABLES[i]));
                }
                for (Class<?> c : Db.TABLES) {
                    List<Field> cols = Db.columns(c);
                    StringBuilder names = new StringBuilder(), marks = new StringBuilder();
                    for (Field f : cols) {
                        if (names.length() > 0) { names.append(','); marks.append(','); }
                        names.append(f.getName()); marks.append('?');
                    }
                    String sql = "INSERT INTO " + Db.tableName(c) + " (" + names + ") VALUES (" + marks + ")";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        for (Object row : db.all(c)) {
                            int i = 1;
                            for (Field f : cols) writeField(ps, i++, f, row);
                            ps.executeUpdate();
                        }
                    }
                }
                conn.commit();
            } catch (SQLException | RuntimeException | IllegalAccessException e) {
                conn.rollback();
                throw new IllegalStateException(e);
            } finally { conn.setAutoCommit(true); }
        } catch (SQLException e) { throw new IllegalStateException("Save failed: " + e.getMessage(), e); }
    }

    void close() { try { conn.close(); } catch (SQLException ignored) { } }

    private static void readField(ResultSet rs, Field f, Object row) throws SQLException, IllegalAccessException {
        String n = f.getName();
        Class<?> t = f.getType();
        if (t == int.class) f.setInt(row, rs.getInt(n));
        else if (t == double.class) f.setDouble(row, rs.getDouble(n));
        else if (t == boolean.class) f.setBoolean(row, rs.getInt(n) != 0);
        else if (t == Integer.class) { int v = rs.getInt(n); f.set(row, rs.wasNull() ? null : v); }
        else f.set(row, rs.getString(n));
    }

    private static void writeField(PreparedStatement ps, int i, Field f, Object row) throws SQLException, IllegalAccessException {
        Class<?> t = f.getType();
        Object v = f.get(row);
        if (v == null) ps.setNull(i, t == Integer.class ? Types.INTEGER : Types.VARCHAR);
        else if (t == int.class || t == Integer.class) ps.setInt(i, (Integer) v);
        else if (t == double.class) ps.setDouble(i, (Double) v);
        else if (t == boolean.class) ps.setInt(i, ((Boolean) v) ? 1 : 0);
        else ps.setString(i, (String) v);
    }
}

/** Prints the DDL plus INSERT statements for every row (to regenerate the Section 10 SQL). */
class SqlDump {
    static void print(Db db, java.io.PrintStream out) {
        out.println("PRAGMA foreign_keys = ON;");
        for (String ddl : Schema.DDL) out.println(ddl + ";");
        out.println();
        try {
            for (Class<?> c : Db.TABLES) {
                for (Object row : db.all(c)) {
                    StringBuilder names = new StringBuilder(), vals = new StringBuilder();
                    for (Field f : Db.columns(c)) {
                        if (names.length() > 0) { names.append(", "); vals.append(", "); }
                        names.append(f.getName());
                        Object v = f.get(row);
                        if (v == null) vals.append("NULL");
                        else if (v instanceof Boolean) vals.append(((Boolean) v) ? 1 : 0);
                        else if (v instanceof String) vals.append('\'').append(((String) v).replace("'", "''")).append('\'');
                        else vals.append(v);
                    }
                    out.println("INSERT INTO " + Db.tableName(c) + " (" + names + ") VALUES (" + vals + ");");
                }
            }
        } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }
}
