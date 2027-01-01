package com.worldpick;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Lightweight Java 17 HTTP server for WorldPick.
 * Handles live API fetching, search, filtering, sorting, and pagination on the backend,
 * and serves streamlined JSON payloads + static frontend assets.
 */
public class Server {

    static {
        System.setProperty("java.net.preferIPv4Stack", "true");
    }

    private static final int DEFAULT_PORT = 3000;
    private static final Path PUBLIC_DIR = Paths.get("frontend").toAbsolutePath().normalize();
    private static final CatalogService CATALOG = new CatalogService();

    private static final Map<String, String> MIME_TYPES = Map.ofEntries(
        Map.entry(".html", "text/html; charset=utf-8"),
        Map.entry(".css", "text/css; charset=utf-8"),
        Map.entry(".js", "application/javascript; charset=utf-8"),
        Map.entry(".json", "application/json; charset=utf-8"),
        Map.entry(".svg", "image/svg+xml"),
        Map.entry(".png", "image/png"),
        Map.entry(".ico", "image/x-icon")
    );

    public static void main(String[] args) throws IOException {
        int port = resolvePort();
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        server.createContext("/api/health", Server::handleHealth);
        server.createContext("/api/catalog", Server::handleCatalog);
        server.createContext("/api/live/tmdb/status", Server::handleTmdbStatus);
        server.createContext("/", Server::handleStatic);

        server.setExecutor(Executors.newFixedThreadPool(12));
        server.start();
        System.out.println("WorldPick Java server running at http://localhost:" + port);
    }

    private static int resolvePort() {
        String envPort = System.getenv("PORT");
        if (envPort != null && !envPort.isBlank()) {
            try {
                return Integer.parseInt(envPort.trim());
            } catch (NumberFormatException ignored) {
                // Fall back to default port
            }
        }
        return DEFAULT_PORT;
    }

    private static void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method Not Allowed");
            return;
        }
        String json = String.format(
            "{\"status\":\"ok\",\"runtime\":\"Java %s\",\"mode\":\"backend-filtered-catalog\"}",
            System.getProperty("java.version")
        );
        sendJson(exchange, 200, json);
    }

    private static void handleTmdbStatus(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method Not Allowed");
            return;
        }
        sendJson(exchange, 200, "{\"configured\":" + CATALOG.isTmdbConfiguredOnServer() + "}");
    }

    private static void handleCatalog(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method Not Allowed");
            return;
        }
        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        String category = params.getOrDefault("category", "all");
        String sub = params.getOrDefault("sub", "all");
        String genre = params.getOrDefault("genre", "all");
        String year = params.getOrDefault("year", "all");
        String imdb = params.getOrDefault("imdb", "all");
        String q = params.getOrDefault("q", "");
        String sort = params.getOrDefault("sort", "rating");
        String ids = params.getOrDefault("ids", "");
        boolean loadMore = "true".equalsIgnoreCase(params.getOrDefault("loadMore", "false"));
        boolean latest = "true".equalsIgnoreCase(params.getOrDefault("latest", "false"));
        int page = 1;
        try {
            page = Integer.parseInt(params.getOrDefault("page", "1"));
        } catch (NumberFormatException ignored) {
        }

        String tmdbHeader = exchange.getRequestHeaders().getFirst("X-TMDB-Key");
        String json = CATALOG.queryCatalogJson(category, sub, genre, year, imdb, q, sort, page, ids, tmdbHeader, loadMore, latest);
        sendJson(exchange, 200, json);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) return map;
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static void handleStatic(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendText(exchange, 405, "Method Not Allowed");
            return;
        }

        String rawPath = exchange.getRequestURI().getPath();
        if (rawPath == null || rawPath.equals("/")) {
            rawPath = "/index.html";
        }

        String relative = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
        Path target = PUBLIC_DIR.resolve(relative).normalize();

        if (!target.startsWith(PUBLIC_DIR)) {
            sendText(exchange, 403, "Forbidden");
            return;
        }

        if (!Files.isRegularFile(target)) {
            target = PUBLIC_DIR.resolve("index.html");
        }

        if (!Files.isRegularFile(target)) {
            sendText(exchange, 404, "Not Found");
            return;
        }

        String contentType = detectMimeType(target.getFileName().toString());
        byte[] content = Files.readAllBytes(target);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, content.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(content);
        }
    }

    private static String detectMimeType(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot >= 0) {
            String ext = filename.substring(dot).toLowerCase();
            return MIME_TYPES.getOrDefault(ext, "application/octet-stream");
        }
        return "application/octet-stream";
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
