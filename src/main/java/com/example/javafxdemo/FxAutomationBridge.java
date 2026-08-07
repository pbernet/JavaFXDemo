package com.example.javafxdemo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextInputControl;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

final class FxAutomationBridge implements AutoCloseable {
    private static final int FX_TIMEOUT_SECONDS = 10;

    private final Map<String, Object> namespace;
    private final HttpServer server;
    private final ExecutorService executor;

    private FxAutomationBridge(Map<String, Object> namespace) throws IOException {
        this.namespace = new LinkedHashMap<>(namespace);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "javafx-automation-bridge");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    static FxAutomationBridge start(Map<String, Object> namespace) throws IOException {
        FxAutomationBridge bridge = new FxAutomationBridge(namespace);
        bridge.server.start();
        return bridge;
    }

    String baseUrl() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            List<String> path = pathSegments(exchange.getRequestURI().getRawPath());

            if (method.equals("GET") && path.equals(List.of("snapshot"))) {
                send(exchange, 200, callOnFxThread(this::snapshot));
                return;
            }
            if (method.equals("POST") && path.equals(List.of("close"))) {
                send(exchange, 202, "{\"closing\":true}");
                Platform.runLater(Platform::exit);
                return;
            }
            if (path.size() >= 2 && path.getFirst().equals("controls")) {
                handleControl(exchange, method, path);
                return;
            }
            if (method.equals("POST") && path.size() == 3
                    && path.getFirst().equals("buttons") && path.getLast().equals("fire")) {
                String buttonData = path.get(1);
                boolean fired = callOnFxThread(() -> fireButtonByData(buttonData));
                if (!fired) {
                    sendError(exchange, 404, "button_not_found", buttonData);
                    return;
                }
                send(exchange, 200, "{\"fired\":true,\"buttonData\":" + quote(buttonData) + "}");
                return;
            }

            if (method.equals("GET") && path.isEmpty()) {
                send(exchange, 200, "{\"endpoints\":[\"GET /snapshot\","
                        + "\"GET /controls/{fxId}\",\"PUT /controls/{fxId}/text\","
                        + "\"POST /controls/{fxId}/fire\",\"POST /buttons/{buttonData}/fire\","
                        + "\"POST /close\"]}");
                return;
            }

            sendError(exchange, 404, "route_not_found",
                    method + " " + exchange.getRequestURI().getPath());
        } catch (IllegalArgumentException exception) {
            sendError(exchange, 400, "invalid_request", exception.getMessage());
        } catch (TimeoutException exception) {
            sendError(exchange, 504, "fx_timeout", exception.getMessage());
        } catch (Exception exception) {
            sendError(exchange, 500, "automation_error", exception.toString());
        } finally {
            exchange.close();
        }
    }

    private void handleControl(HttpExchange exchange, String method, List<String> path) throws Exception {
        String id = path.get(1);
        Object control = namespace.get(id);
        if (!(control instanceof Node node)) {
            sendError(exchange, 404, "control_not_found", id);
            return;
        }

        if (method.equals("GET") && path.size() == 2) {
            send(exchange, 200, callOnFxThread(() -> describeNode(node)));
            return;
        }
        if (method.equals("PUT") && path.size() == 3 && path.getLast().equals("text")) {
            String text = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean changed = callOnFxThread(() -> setText(node, text));
            if (!changed) {
                sendError(exchange, 409, "unsupported_operation", id + " does not accept text");
                return;
            }
            send(exchange, 200, callOnFxThread(() -> describeNode(node)));
            return;
        }
        if (method.equals("POST") && path.size() == 3 && path.getLast().equals("fire")) {
            boolean fired = callOnFxThread(() -> fire(node));
            if (!fired) {
                sendError(exchange, 409, "unsupported_operation", id + " cannot be fired");
                return;
            }
            send(exchange, 200, "{\"fired\":true,\"id\":" + quote(id) + "}");
            return;
        }

        sendError(exchange, 405, "unsupported_operation", method + " " + exchange.getRequestURI().getPath());
    }

    private boolean setText(Node node, String text) {
        if (node instanceof TextInputControl textInput) {
            textInput.setText(text);
            return true;
        }
        return false;
    }

    private boolean fire(Node node) {
        if (node instanceof ButtonBase button && !button.isDisabled()) {
            button.fire();
            return true;
        }
        return false;
    }

    private boolean fireButtonByData(String requestedData) {
        for (Window window : Window.getWindows()) {
            if (!window.isShowing() || window.getScene() == null) {
                continue;
            }
            for (Node node : descendants(window.getScene().getRoot())) {
                if (node instanceof ButtonBase button && button.isVisible() && !button.isDisabled()) {
                    ButtonBar.ButtonData data = ButtonBar.getButtonData(button);
                    if (data != null && data.name().equals(requestedData)) {
                        button.fire();
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private String snapshot() {
        List<Map.Entry<String, Node>> controls = namespace.entrySet().stream()
                .filter(entry -> entry.getValue() instanceof Node)
                .map(entry -> Map.entry(entry.getKey(), (Node) entry.getValue()))
                .sorted(Map.Entry.comparingByKey())
                .toList();

        StringBuilder json = new StringBuilder("{\"controls\":{");
        for (int index = 0; index < controls.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            Map.Entry<String, Node> entry = controls.get(index);
            json.append(quote(entry.getKey())).append(':').append(describeNode(entry.getValue()));
        }
        json.append("},\"windows\":[");

        List<Window> windows = Window.getWindows().stream()
                .filter(Window::isShowing)
                .sorted(Comparator.comparing(window -> window instanceof Stage stage ? stage.getTitle() : ""))
                .toList();
        for (int index = 0; index < windows.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append(describeWindow(windows.get(index)));
        }
        return json.append("]}").toString();
    }

    private String describeWindow(Window window) {
        StringBuilder json = new StringBuilder("{\"type\":")
                .append(quote(window.getClass().getSimpleName()));
        if (window instanceof Stage stage) {
            json.append(",\"title\":").append(quote(stage.getTitle()));
        }
        json.append(",\"buttons\":[");

        Scene scene = window.getScene();
        List<ButtonBase> buttons = scene == null ? List.of() : descendants(scene.getRoot()).stream()
                .filter(ButtonBase.class::isInstance)
                .map(ButtonBase.class::cast)
                .filter(Node::isVisible)
                .toList();
        for (int index = 0; index < buttons.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append(describeNode(buttons.get(index)));
        }
        return json.append("]}").toString();
    }

    private String describeNode(Node node) {
        StringBuilder json = new StringBuilder("{\"type\":")
                .append(quote(node.getClass().getSimpleName()))
                .append(",\"id\":").append(quote(node.getId()))
                .append(",\"visible\":").append(node.isVisible())
                .append(",\"disabled\":").append(node.isDisabled());
        if (node instanceof TextInputControl textInput) {
            json.append(",\"text\":").append(quote(textInput.getText()));
        } else if (node instanceof Labeled labeled) {
            json.append(",\"text\":").append(quote(labeled.getText()));
        }
        if (node instanceof ButtonBase button) {
            ButtonBar.ButtonData data = ButtonBar.getButtonData(button);
            if (data != null) {
                json.append(",\"buttonData\":").append(quote(data.name()));
            }
        }
        return json.append('}').toString();
    }

    private static List<Node> descendants(Node root) {
        List<Node> nodes = new ArrayList<>();
        nodes.add(root);
        if (root instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                nodes.addAll(descendants(child));
            }
        }
        return nodes;
    }

    private static List<String> pathSegments(String rawPath) {
        List<String> segments = new ArrayList<>();
        for (String segment : rawPath.split("/")) {
            if (!segment.isEmpty()) {
                segments.add(URLDecoder.decode(segment, StandardCharsets.UTF_8));
            }
        }
        return segments;
    }

    private static <T> T callOnFxThread(Callable<T> action) throws Exception {
        if (Platform.isFxApplicationThread()) {
            return action.call();
        }
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        try {
            return task.get(FX_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception nested) {
                throw nested;
            }
            throw exception;
        }
    }

    private static void sendError(HttpExchange exchange, int status, String code, String detail) throws IOException {
        send(exchange, status, "{\"error\":" + quote(code) + ",\"detail\":" + quote(detail) + "}");
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }
}
