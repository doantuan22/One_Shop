import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fallback MySQL SQL-script runner used by Initialize-OneShopDatabase.ps1 and initialize-database.sh
 * when the native mysql CLI is not installed. Run with Java 21 + mysql-connector-j on the classpath:
 *   java -cp <mysql-connector-j.jar> scripts/db/MySqlScriptRunner.java --host ... --port ... --user ... [--db ...] [--ssl] [--var k=v] (--file path | --query sql)
 * Password is read from MYSQL_PWD or DB_PASSWORD environment variables (never CLI arguments).
 */
public final class MySqlScriptRunner {

    public static void main(String[] args) throws Exception {
        String host = "localhost";
        int port = 3306;
        String user = null;
        String db = "";
        boolean useSsl = false;
        Path file = null;
        String query = null;
        Map<String, String> vars = new LinkedHashMap<>();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--host" -> host = requireArg(args, ++i, "--host");
                case "--port" -> port = Integer.parseInt(requireArg(args, ++i, "--port"));
                case "--user" -> user = requireArg(args, ++i, "--user");
                case "--db" -> db = requireArg(args, ++i, "--db");
                case "--ssl" -> useSsl = true;
                case "--file" -> file = Path.of(requireArg(args, ++i, "--file"));
                case "--query" -> query = requireArg(args, ++i, "--query");
                case "--var" -> {
                    String kv = requireArg(args, ++i, "--var");
                    int eq = kv.indexOf('=');
                    if (eq <= 0) {
                        throw new IllegalArgumentException("--var expects key=value");
                    }
                    vars.put(kv.substring(0, eq), kv.substring(eq + 1));
                }
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }

        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("--user is required");
        }
        if ((file == null) == (query == null)) {
            throw new IllegalArgumentException("Specify exactly one of --file or --query");
        }

        String password = System.getenv("MYSQL_PWD");
        if (password == null || password.isEmpty()) {
            password = System.getenv("DB_PASSWORD");
        }
        if (password == null) {
            password = "";
        }

        String dbPart = (db == null || db.isBlank() || "-".equals(db)) ? "" : "/" + db;
        String url = String.format(
                "jdbc:mysql://%s:%d%s?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Ho_Chi_Minh&allowPublicKeyRetrieval=true&useSSL=%s",
                host, port, dbPart, useSsl);

        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            for (Map.Entry<String, String> entry : vars.entrySet()) {
                String varName = entry.getKey();
                if (!varName.matches("[A-Za-z0-9_]+")) {
                    throw new IllegalArgumentException("Invalid SQL variable name: " + varName);
                }
                try (PreparedStatement ps = conn.prepareStatement("SET @" + varName + " = ?")) {
                    ps.setString(1, entry.getValue());
                    ps.execute();
                }
            }

            List<String> statements = file != null
                    ? splitSqlStatements(Files.readString(file, StandardCharsets.UTF_8))
                    : splitSqlStatements(query);

            try (Statement st = conn.createStatement()) {
                for (String sql : statements) {
                    boolean hasResult = st.execute(sql);
                    if (hasResult) {
                        try (ResultSet rs = st.getResultSet()) {
                            printResultSet(rs);
                        }
                    }
                }
            }
        } catch (SQLException | IOException ex) {
            System.err.println("MySQL error: " + ex.getMessage());
            System.exit(1);
        }
    }

    private static String requireArg(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[idx];
    }

    private static void printResultSet(ResultSet rs) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int cols = meta.getColumnCount();
        StringBuilder header = new StringBuilder();
        for (int c = 1; c <= cols; c++) {
            if (c > 1) header.append('\t');
            header.append(meta.getColumnLabel(c));
        }
        System.out.println(header);
        while (rs.next()) {
            StringBuilder row = new StringBuilder();
            for (int c = 1; c <= cols; c++) {
                if (c > 1) row.append('\t');
                String val = rs.getString(c);
                row.append(val == null ? "NULL" : val);
            }
            System.out.println(row);
        }
    }

    /**
     * Splits SQL text on top-level semicolons while respecting single-quoted strings,
     * double-quoted/backtick identifiers, and -- / /* * / comments.
     */
    static List<String> splitSqlStatements(String sql) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int len = sql.length();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = 0; i < len; i++) {
            char ch = sql.charAt(i);
            char next = (i + 1 < len) ? sql.charAt(i + 1) : '\0';

            if (inLineComment) {
                if (ch == '\n') {
                    inLineComment = false;
                    cur.append(ch);
                }
                continue;
            }
            if (inBlockComment) {
                if (ch == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }

            if (inSingle) {
                cur.append(ch);
                if (ch == '\\' && i + 1 < len) {
                    cur.append(sql.charAt(++i));
                } else if (ch == '\'' && next == '\'') {
                    cur.append(sql.charAt(++i));
                } else if (ch == '\'') {
                    inSingle = false;
                }
                continue;
            }
            if (inDouble) {
                cur.append(ch);
                if (ch == '\\' && i + 1 < len) {
                    cur.append(sql.charAt(++i));
                } else if (ch == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inBacktick) {
                cur.append(ch);
                if (ch == '`') {
                    inBacktick = false;
                }
                continue;
            }

            if (ch == '-' && next == '-' && (i + 2 >= len || Character.isWhitespace(sql.charAt(i + 2)))) {
                inLineComment = true;
                i++;
                continue;
            }
            if (ch == '#') {
                inLineComment = true;
                continue;
            }
            if (ch == '/' && next == '*') {
                inBlockComment = true;
                i++;
                continue;
            }

            if (ch == '\'') {
                inSingle = true;
                cur.append(ch);
            } else if (ch == '"') {
                inDouble = true;
                cur.append(ch);
            } else if (ch == '`') {
                inBacktick = true;
                cur.append(ch);
            } else if (ch == ';') {
                String stmt = cur.toString().trim();
                if (!stmt.isEmpty()) {
                    out.add(stmt);
                }
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }

        String tail = cur.toString().trim();
        if (!tail.isEmpty()) {
            out.add(tail);
        }
        return out;
    }
}
