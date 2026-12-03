import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public class LibraryServer {

    private static final String DB_URL = "jdbc:sqlite:library.db";

    public static void main(String[] args) throws Exception {
        Class.forName("org.sqlite.JDBC");
        initDatabase();

        HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
        server.createContext("/api/books", LibraryServer::handleBooks);
        server.createContext("/api/login", LibraryServer::handleLogin);
        server.createContext("/api/borrow", LibraryServer::handleBorrow);
        server.createContext("/api/return", LibraryServer::handleReturn);

        server.setExecutor(null);
        server.start();
        System.out.println("Pure Java + SQLite Server started at http://localhost:8080");
    }

    private static void initDatabase() throws SQLException {
        try (Connection conn = DriverManager.getConnection(DB_URL);
             Statement stmt = conn.createStatement()) {

            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS books (" +
                "id TEXT PRIMARY KEY, " +
                "title TEXT NOT NULL, " +
                "author TEXT NOT NULL, " +
                "status TEXT NOT NULL)"
            );

            stmt.executeUpdate(
                "CREATE TABLE IF NOT EXISTS users (" +
                "username TEXT PRIMARY KEY, " +
                "password TEXT NOT NULL, " +
                "role TEXT NOT NULL)"
            );

            ResultSet rs = stmt.executeQuery("SELECT COUNT(*) AS cnt FROM books");
            if (rs.next() && rs.getInt("cnt") == 0) {
                stmt.executeUpdate("INSERT INTO books VALUES ('BK101', 'Data Structures & Algorithms', 'Narasimha Karumanchi', 'Available')");
                stmt.executeUpdate("INSERT INTO books VALUES ('BK102', 'Operating System Concepts', 'Abraham Silberschatz', 'Available')");
                stmt.executeUpdate("INSERT INTO books VALUES ('BK103', 'Clean Code', 'Robert C. Martin', 'Borrowed')");
            }

            stmt.executeUpdate("INSERT OR IGNORE INTO users VALUES ('admin', '1234', 'admin')");
            stmt.executeUpdate("INSERT OR IGNORE INTO users VALUES ('staff', '1234', 'staff')");
            stmt.executeUpdate("INSERT OR IGNORE INTO users VALUES ('student', '1234', 'student')");
        }
    }

    private static void addCorsHeaders(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
    }

    private static void sendJson(HttpExchange exchange, int statusCode, String json) throws IOException {
        addCorsHeaders(exchange);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String extractJsonValue(String json, String key) {
        String search = "\"" + key + "\"";
        int idx = json.indexOf(search);
        if (idx == -1) return "";
        int colon = json.indexOf(":", idx);
        if (colon == -1) return "";
        int firstQuote = json.indexOf("\"", colon);
        if (firstQuote == -1) return "";
        int secondQuote = json.indexOf("\"", firstQuote + 1);
        if (secondQuote == -1) return "";
        return json.substring(firstQuote + 1, secondQuote);
    }

    private static void handleLogin(HttpExchange exchange) throws IOException {
        addCorsHeaders(exchange);
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }

        String body = readBody(exchange);
        String username = extractJsonValue(body, "username");
        String password = extractJsonValue(body, "password");

        String sql = "SELECT role FROM users WHERE username = ? AND password = ?";
        try (Connection conn = DriverManager.getConnection(DB_URL);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, username);
            pstmt.setString(2, password);
            ResultSet rs = pstmt.executeQuery();
            if (rs.next()) {
                String role = rs.getString("role");
                sendJson(exchange, 200, "{\"status\":\"success\",\"role\":\"" + escape(role) + "\"}");
            } else {
                sendJson(exchange, 401, "{\"status\":\"error\",\"message\":\"Invalid username or password\"}");
            }
        } catch (SQLException e) {
            sendJson(exchange, 500, "{\"status\":\"error\",\"message\":\"" + escape(e.getMessage()) + "\"}");
        }
    }

    private static void handleBooks(HttpExchange exchange) throws IOException {
        addCorsHeaders(exchange);
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }

        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            StringBuilder sb = new StringBuilder("[");
            try (Connection conn = DriverManager.getConnection(DB_URL);
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT id, title, author, status FROM books")) {
                boolean first = true;
                while (rs.next()) {
                    if (!first) sb.append(",");
                    first = false;
                    sb.append("{")
                      .append("\"id\":\"").append(escape(rs.getString("id"))).append("\",")
                      .append("\"title\":\"").append(escape(rs.getString("title"))).append("\",")
                      .append("\"author\":\"").append(escape(rs.getString("author"))).append("\",")
                      .append("\"status\":\"").append(escape(rs.getString("status"))).append("\"")
                      .append("}");
                }
            } catch (SQLException e) {
                sendJson(exchange, 500, "{\"error\":\"" + escape(e.getMessage()) + "\"}");
                return;
            }
            sb.append("]");
            sendJson(exchange, 200, sb.toString());
            return;
        }

        if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            String body = readBody(exchange);
            String id = extractJsonValue(body, "id");
            String title = extractJsonValue(body, "title");
            String author = extractJsonValue(body, "author");
            String status = extractJsonValue(body, "status");
            if (status.isEmpty()) status = "Available";

            String sql = "INSERT OR REPLACE INTO books (id, title, author, status) VALUES (?, ?, ?, ?)";
            try (Connection conn = DriverManager.getConnection(DB_URL);
                 PreparedStatement pstmt = conn.prepareStatement(sql)) {
                pstmt.setString(1, id);
                pstmt.setString(2, title);
                pstmt.setString(3, author);
                pstmt.setString(4, status);
                pstmt.executeUpdate();
                sendJson(exchange, 200, "{\"status\":\"success\",\"message\":\"Saved to SQLite\"}");
            } catch (SQLException e) {
                sendJson(exchange, 500, "{\"status\":\"error\",\"message\":\"" + escape(e.getMessage()) + "\"}");
            }
            return;
        }

        sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
    }

    private static void handleBorrow(HttpExchange exchange) throws IOException {
        updateBookStatus(exchange, "Borrowed");
    }

    private static void handleReturn(HttpExchange exchange) throws IOException {
        updateBookStatus(exchange, "Available");
    }

    private static void updateBookStatus(HttpExchange exchange, String newStatus) throws IOException {
        addCorsHeaders(exchange);
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }

        String body = readBody(exchange);
        String id = extractJsonValue(body, "id");
        if (id.isEmpty()) {
            sendJson(exchange, 400, "{\"status\":\"error\",\"message\":\"Book id is required\"}");
            return;
        }

        String sql = "UPDATE books SET status = ? WHERE id = ?";
        try (Connection conn = DriverManager.getConnection(DB_URL);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, newStatus);
            pstmt.setString(2, id);
            int rows = pstmt.executeUpdate();
            if (rows > 0) {
                sendJson(exchange, 200, "{\"status\":\"success\",\"id\":\"" + escape(id) + "\",\"bookStatus\":\"" + newStatus + "\"}");
            } else {
                sendJson(exchange, 404, "{\"status\":\"error\",\"message\":\"Book not found\"}");
            }
        } catch (SQLException e) {
            sendJson(exchange, 500, "{\"status\":\"error\",\"message\":\"" + escape(e.getMessage()) + "\"}");
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}