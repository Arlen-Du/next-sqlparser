package com.arlenet.sqlparser.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;

/**
 * Next-SqlParser 图形化 SQL 血缘解析工具启动入口
 * <p>
 * 用法：java -jar next-sqlparser-web-1.0-SNAPSHOT-shaded.jar [--port=8080] [--driver-dir=./drivers]
 */
public class SqlParserWebApplication {

    public static final int DEFAULT_PORT = 8080;
    private static final String APP_VERSION = loadVersion();

    public static String getVersion() {
        return APP_VERSION;
    }

    private static String loadVersion() {
        try (InputStream is = SqlParserWebApplication.class.getResourceAsStream("/app-version.properties")) {
            if (is != null) {
                Properties props = new Properties();
                props.load(is);
                String v = props.getProperty("version");
                if (v != null && !v.trim().isEmpty() && !v.contains("${")) {
                    return v.trim();
                }
            }
        } catch (IOException ignored) {
        }
        String pkgVer = SqlParserWebApplication.class.getPackage().getImplementationVersion();
        return (pkgVer != null && !pkgVer.trim().isEmpty()) ? pkgVer.trim() : "dev";
    }

    public static void main(String[] args) throws IOException {
        int port = resolvePort(args);
        String driverDir = resolveDriverDir(args);
        List<String> extDrivers = JdbcDriverLoader.loadDriversFromDirectory(driverDir);
        HttpServer server = start(port);
        int boundPort = server.getAddress().getPort();
        System.out.println("============================================================");
        System.out.println("  Next-SqlParser Lineage Studio v" + APP_VERSION + " started!");
        System.out.println("  URL: http://localhost:" + boundPort);
        if (!extDrivers.isEmpty()) {
            System.out.println("  Loaded External JDBC Drivers: " + extDrivers);
        }
        System.out.println("  Press Ctrl+C to stop.");
        System.out.println("============================================================");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(1)));
    }

    public static HttpServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        LineageApiHandler apiHandler = new LineageApiHandler();
        server.createContext("/api/", apiHandler);
        server.createContext("/", new StaticResourceHandler());
        server.setExecutor(Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "sqlparser-http-worker");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        return server;
    }

    private static int resolvePort(String[] args) {
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if (arg.startsWith("--port=")) {
                    return Integer.parseInt(arg.substring("--port=".length()));
                } else if (("-p".equals(arg) || "--port".equals(arg)) && i + 1 < args.length) {
                    return Integer.parseInt(args[i + 1]);
                }
            }
        }
        String envPort = System.getProperty("server.port");
        if (envPort != null && !envPort.trim().isEmpty()) {
            return Integer.parseInt(envPort.trim());
        }
        return DEFAULT_PORT;
    }

    private static String resolveDriverDir(String[] args) {
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if (arg.startsWith("--driver-dir=")) {
                    return arg.substring("--driver-dir=".length());
                } else if ("--driver-dir".equals(arg) && i + 1 < args.length) {
                    return args[i + 1];
                }
            }
        }
        String prop = System.getProperty("sqlparser.driver.dir");
        if (prop != null && !prop.trim().isEmpty()) {
            return prop.trim();
        }
        return "./drivers";
    }

    static class StaticResourceHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (path == null || "/".equals(path)) {
                path = "/index.html";
            }
            if (path.contains("..")) {
                sendText(exchange, 403, "Forbidden");
                return;
            }

            String resourcePath = "/static" + path;
            try (InputStream is = SqlParserWebApplication.class.getResourceAsStream(resourcePath)) {
                if (is == null) {
                    sendText(exchange, 404, "Not Found: " + path);
                    return;
                }
                byte[] bytes = readAllBytes(is);
                exchange.getResponseHeaders().set("Content-Type", contentType(path));
                exchange.getResponseHeaders().set("Cache-Control", "no-cache");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        }

        private byte[] readAllBytes(InputStream is) throws IOException {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }

        private String contentType(String path) {
            if (path.endsWith(".html")) {
                return "text/html; charset=UTF-8";
            } else if (path.endsWith(".css")) {
                return "text/css; charset=UTF-8";
            } else if (path.endsWith(".js")) {
                return "application/javascript; charset=UTF-8";
            } else if (path.endsWith(".svg")) {
                return "image/svg+xml";
            } else if (path.endsWith(".png")) {
                return "image/png";
            } else if (path.endsWith(".json")) {
                return "application/json; charset=UTF-8";
            }
            return "application/octet-stream";
        }

        private void sendText(HttpExchange exchange, int status, String text) throws IOException {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }
}
