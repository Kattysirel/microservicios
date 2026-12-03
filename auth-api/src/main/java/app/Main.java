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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

public class Main {
    static final Gson GSON = new Gson();
    static final String DB_PATH = System.getenv().getOrDefault("DB_PATH", "data/auth.db");
    // DB_TYPE=sqlite (local, por defecto) o dynamodb (AWS)
    static final boolean DYNAMO = System.getenv().getOrDefault("DB_TYPE", "sqlite").equalsIgnoreCase("dynamodb");
    static final String TABLE = System.getenv().getOrDefault("DYNAMODB_TABLE", "auth_table");
    static final String LOG_PREFIX = "LOG#";
    static DynamoDbClient dynamo;

    record Credentials(String username, String password) {}

    static Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + DB_PATH);
    }

    static String hash(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 100_000, 256);
        byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        return HexFormat.of().formatHex(key);
    }

    static void sqlInitDatabase() throws Exception {
        File parent = new File(DB_PATH).getAbsoluteFile().getParentFile();
        parent.mkdirs();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS credentials (username TEXT PRIMARY KEY, salt TEXT NOT NULL, password_hash TEXT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS login_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL, success INTEGER NOT NULL, created_at TEXT NOT NULL)");
        }
        saveUser("admin", "admin123");
    }

    static boolean sqlSaveUser(String username, String password) throws Exception {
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

    static List<Map<String, Object>> sqlListCredentials() throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT username FROM credentials ORDER BY username")) {
            while (r.next()) list.add(Map.of("username", r.getString("username")));
        }
        return list;
    }

    static boolean sqlUpdatePassword(String username, String password) throws Exception {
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

    static boolean sqlDeleteCredential(String username) throws SQLException {
        try (Connection c = connect();
             PreparedStatement p = c.prepareStatement("DELETE FROM credentials WHERE username = ?")) {
            p.setString(1, username);
            return p.executeUpdate() == 1;
        }
    }


    // ---------- DynamoDB (tabla auth_table, clave de particion "username" String) ----------
    // Credenciales: username, salt, password_hash. Intentos de login: username = "LOG#<marca de tiempo>".

    static String str(Map<String, AttributeValue> item, String key) {
        AttributeValue v = item.get(key);
        return v == null ? null : v.s();
    }

    static List<Map<String, AttributeValue>> scanAll() {
        List<Map<String, AttributeValue>> all = new ArrayList<>();
        for (ScanResponse page : dynamo.scanPaginator(ScanRequest.builder().tableName(TABLE).build())) {
            all.addAll(page.items());
        }
        return all;
    }

    static boolean ddbSaveUser(String username, String password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try {
            dynamo.putItem(PutItemRequest.builder().tableName(TABLE)
                    .item(Map.of(
                            "username", AttributeValue.fromS(username),
                            "salt", AttributeValue.fromS(HexFormat.of().formatHex(salt)),
                            "password_hash", AttributeValue.fromS(hash(password, salt))))
                    .conditionExpression("attribute_not_exists(username)")
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    static List<Map<String, Object>> ddbListCredentials() {
        List<Map<String, Object>> list = new ArrayList<>();
        scanAll().stream()
                .map(i -> str(i, "username"))
                .filter(u -> u != null && !u.startsWith(LOG_PREFIX))
                .sorted()
                .forEach(u -> list.add(Map.of("username", u)));
        return list;
    }

    static boolean ddbUpdatePassword(String username, String password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try {
            dynamo.updateItem(UpdateItemRequest.builder().tableName(TABLE)
                    .key(Map.of("username", AttributeValue.fromS(username)))
                    .updateExpression("SET salt = :s, password_hash = :h")
                    .conditionExpression("attribute_exists(username)")
                    .expressionAttributeValues(Map.of(
                            ":s", AttributeValue.fromS(HexFormat.of().formatHex(salt)),
                            ":h", AttributeValue.fromS(hash(password, salt))))
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    static boolean ddbDeleteCredential(String username) {
        try {
            dynamo.deleteItem(DeleteItemRequest.builder().tableName(TABLE)
                    .key(Map.of("username", AttributeValue.fromS(username)))
                    .conditionExpression("attribute_exists(username)")
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    static boolean ddbCheckLogin(Credentials cr) throws Exception {
        boolean valid = false;
        Map<String, AttributeValue> item = dynamo.getItem(GetItemRequest.builder().tableName(TABLE)
                .key(Map.of("username", AttributeValue.fromS(cr.username()))).build()).item();
        if (item != null && !item.isEmpty() && str(item, "salt") != null) {
            String candidate = hash(cr.password(), HexFormat.of().parseHex(str(item, "salt")));
            valid = MessageDigest.isEqual(candidate.getBytes(), str(item, "password_hash").getBytes());
        }
        String key = LOG_PREFIX + String.format("%013d", System.currentTimeMillis()) + "-"
                + String.format("%06d", new SecureRandom().nextInt(1_000_000));
        dynamo.putItem(PutItemRequest.builder().tableName(TABLE).item(Map.of(
                "username", AttributeValue.fromS(key),
                "log_username", AttributeValue.fromS(cr.username()),
                "success", AttributeValue.fromBool(valid),
                "created_at", AttributeValue.fromS(Instant.now().toString()))).build());
        return valid;
    }

    static List<Map<String, Object>> ddbLogs() {
        List<Map<String, AttributeValue>> items = scanAll().stream()
                .filter(i -> str(i, "username") != null && str(i, "username").startsWith(LOG_PREFIX))
                .sorted(Comparator.comparing(i -> str(i, "username")))
                .toList();
        List<Map<String, Object>> list = new ArrayList<>();
        int n = 1;
        for (Map<String, AttributeValue> i : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", n++);
            row.put("username", str(i, "log_username"));
            row.put("success", Boolean.TRUE.equals(i.get("success").bool()));
            row.put("created_at", str(i, "created_at"));
            list.add(row);
        }
        return list;
    }

    // ---------- Seleccion segun DB_TYPE ----------

    static void initDatabase() throws Exception {
        if (DYNAMO) {
            String region = System.getenv().getOrDefault("AWS_REGION", System.getenv().getOrDefault("AWS_DEFAULT_REGION", "us-east-1"));
            dynamo = DynamoDbClient.builder().region(Region.of(region)).build();
            ddbSaveUser("admin", "admin123");
        } else {
            sqlInitDatabase();
        }
    }

    static boolean saveUser(String u, String p) throws Exception { return DYNAMO ? ddbSaveUser(u, p) : sqlSaveUser(u, p); }
    static List<Map<String, Object>> listCredentials() throws Exception { return DYNAMO ? ddbListCredentials() : sqlListCredentials(); }
    static boolean updatePassword(String u, String p) throws Exception { return DYNAMO ? ddbUpdatePassword(u, p) : sqlUpdatePassword(u, p); }
    static boolean deleteCredential(String u) throws Exception { return DYNAMO ? ddbDeleteCredential(u) : sqlDeleteCredential(u); }
    static boolean checkLogin(Credentials cr) throws Exception { return DYNAMO ? ddbCheckLogin(cr) : sqlCheckLogin(cr); }
    static List<Map<String, Object>> logs() throws Exception { return DYNAMO ? ddbLogs() : sqlLogs(); }

    static String readPassword(HttpExchange ex) throws IOException {
        try {
            String json = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Credentials cr = GSON.fromJson(json, Credentials.class);
            return cr == null || cr.password() == null || cr.password().isEmpty() ? null : cr.password();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean sqlCheckLogin(Credentials cr) throws Exception {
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

    static List<Map<String, Object>> sqlLogs() throws SQLException {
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
                send(ex, 200, Map.of("status", "ok", "service", "auth-api", "db", DYNAMO ? "dynamodb" : "sqlite"));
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
        System.out.println("Auth API en el puerto 8001 (db: " + (DYNAMO ? "dynamodb" : "sqlite") + ")");
    }
}
