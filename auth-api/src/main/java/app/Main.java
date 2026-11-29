package app;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class Main {
    static final Gson GSON = new Gson();
    static final String DB_PATH = System.getenv().getOrDefault("DB_PATH", "data/auth.db");

    record Credentials(String username, String password) {}

    static Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + DB_PATH);
    }

    static String hash(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 100_000, 256);
        byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        return HexFormat.of().formatHex(key);
    }

    static void initDatabase() throws Exception {
        File parent = new File(DB_PATH).getAbsoluteFile().getParentFile();
        parent.mkdirs();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS credentials (username TEXT PRIMARY KEY, salt TEXT NOT NULL, password_hash TEXT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS login_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL, success INTEGER NOT NULL, created_at TEXT NOT NULL)");
        }
        saveUser("admin", "admin123");
    }

    static boolean saveUser(String username, String password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try (Connection c = connect();
             PreparedStatement p = c.prepareStatement("INSERT OR IGNORE INTO credentials VALUES (?, ?, ?)")) {
            p.setString(1, username);
            p.setString(2, HexFormat.of().formatHex(salt));
            p.setString(3, hash(password, salt));
            return p.executeUpdate() == 1;
        }
    }

    static List<Map<String, Object>> listCredentials() throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT username FROM credentials ORDER BY username")) {
            while (r.next()) list.add(Map.of("username", r.getString("username")));
        }
        return list;
    }

    static boolean updatePassword(String username, String password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try (Connection c = connect();
             PreparedStatement p = c.prepareStatement("UPDATE credentials SET salt = ?, password_hash = ? WHERE username = ?")) {
            p.setString(1, HexFormat.of().formatHex(salt));
            p.setString(2, hash(password, salt));
            p.setString(3, username);
            return p.executeUpdate() == 1;
        }
    }

    static boolean deleteCredential(String username) throws SQLException {
        try (Connection c = connect();
             PreparedStatement p = c.prepareStatement("DELETE FROM credentials WHERE username = ?")) {
            p.setString(1, username);
            return p.executeUpdate() == 1;
        }
    }

    static String readPassword(HttpExchange ex) throws IOException {
        try {
            String json = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Credentials cr = GSON.fromJson(json, Credentials.class);
            return cr == null || cr.password() == null || cr.password().isEmpty() ? null : cr.password();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean checkLogin(Credentials cr) throws Exception {
        boolean valid = false;
        try (Connection c = connect()) {
            try (PreparedStatement p = c.prepareStatement("SELECT salt, password_hash FROM credentials WHERE username = ?")) {
                p.setString(1, cr.username());
                try (ResultSet r = p.executeQuery()) {
                    if (r.next()) {
                        String candidate = hash(cr.password(), HexFormat.of().parseHex(r.getString("salt")));
                        valid = MessageDigest.isEqual(candidate.getBytes(), r.getString("password_hash").getBytes());
                    }
                }
            }
            try (PreparedStatement p = c.prepareStatement("INSERT INTO login_logs (username, success, created_at) VALUES (?, ?, ?)")) {
                p.setString(1, cr.username());
                p.setInt(2, valid ? 1 : 0);
                p.setString(3, Instant.now().toString());
                p.executeUpdate();
            }
        }
        return valid;
    }

    static List<Map<String, Object>> logs() throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT id, username, success, created_at FROM login_logs ORDER BY id")) {
            while (r.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", r.getInt("id"));
                row.put("username", r.getString("username"));
                row.put("success", r.getInt("success") == 1);
                row.put("created_at", r.getString("created_at"));
                list.add(row);
            }
        }
        return list;
    }

    static void send(HttpExchange ex, int code, Object body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    static Credentials readCredentials(HttpExchange ex) throws IOException {
        try {
            String json = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Credentials cr = GSON.fromJson(json, Credentials.class);
            if (cr == null || cr.username() == null || cr.password() == null
                    || cr.username().isBlank() || cr.password().isEmpty()) return null;
            return cr;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static void route(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (method.equals("GET") && path.equals("/health")) {
                send(ex, 200, Map.of("status", "ok", "service", "auth-api"));
            } else if (method.equals("GET") && path.equals("/logs")) {
                send(ex, 200, logs());
            } else if (method.equals("GET") && path.equals("/credentials")) {
                send(ex, 200, listCredentials());
            } else if (method.equals("PUT") && path.startsWith("/credentials/")) {
                String username = path.substring("/credentials/".length());
                String password = readPassword(ex);
                if (password == null) send(ex, 400, Map.of("error", "password es obligatorio"));
                else if (updatePassword(username, password)) send(ex, 200, Map.of("message", "Credencial actualizada"));
                else send(ex, 404, Map.of("error", "Usuario no encontrado"));
            } else if (method.equals("DELETE") && path.startsWith("/credentials/")) {
                if (deleteCredential(path.substring("/credentials/".length()))) send(ex, 200, Map.of("message", "Credencial eliminada"));
                else send(ex, 404, Map.of("error", "Usuario no encontrado"));
            } else if (method.equals("POST") && (path.equals("/login") || path.equals("/register"))) {
                Credentials cr = readCredentials(ex);
                if (cr == null) {
                    send(ex, 400, Map.of("error", "username y password son obligatorios"));
                } else if (path.equals("/register")) {
                    if (saveUser(cr.username(), cr.password())) send(ex, 201, Map.of("message", "Credencial registrada"));
                    else send(ex, 409, Map.of("error", "El usuario ya existe"));
                } else if (checkLogin(cr)) {
                    send(ex, 200, Map.of("valid", true, "message", "Credenciales validas"));
                } else {
                    send(ex, 401, Map.of("valid", false, "message", "Credenciales invalidas"));
                }
            } else {
                send(ex, 404, Map.of("error", "Ruta no encontrada"));
            }
        } catch (Exception e) {
            e.printStackTrace();
            send(ex, 500, Map.of("error", "Error interno"));
        }
    }

    public static void main(String[] args) throws Exception {
        initDatabase();
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", 8001), 0);
        server.createContext("/", Main::route);
        server.start();
        System.out.println("Auth API en el puerto 8001");
    }
}
