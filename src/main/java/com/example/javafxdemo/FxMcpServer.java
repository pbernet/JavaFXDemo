package com.example.javafxdemo;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ImageContent;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.testfx.api.FxRobot;
import org.testfx.api.FxToolkit;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/**
 * Lets a coding agent drive a JavaFX application over MCP (stdio), like Playwright MCP does for browsers.
 * The application runs unmodified in this JVM, launched on the first tool call; FxRobot performs user-like input on it.
 * <p>
 * Usage: {@code FxMcpServer [--headless[=true|false]] <ApplicationClass> [application args...]}
 * <br>{@code --headless}: run on Monocle (no window, no real mouse/keyboard), e.g. for CI or to keep the desktop free.
 * <p>
 * Controls are addressed by their {@code fx:id}, which FXML also sets as the node id.
 */
public final class FxMcpServer {
    private static final int FX_TIMEOUT_SECONDS = 10;
    private static final int WAIT_TIMEOUT_SECONDS = 30;
    private static final Map<String, Object> ID_SCHEMA = Map.of("type", "string", "description", "fx:id of the control");

    // MCP clients start every registered server up front: launch the application on the first tool call instead,
    // so only the application a prompt actually uses opens a window
    private static Callable<Void> launcher;
    private static boolean launched;

    private final FxRobot robot = new FxRobot();

    public static void main(String[] args) throws Exception {
        // stdout carries the MCP protocol: anything else printed there would corrupt it
        PrintStream protocolOut = System.out;
        System.setOut(System.err);

        List<String> arguments = new ArrayList<>(List.of(args));
        boolean headless = arguments.contains("--headless") || arguments.contains("--headless=true");
        arguments.removeIf(argument -> argument.startsWith("--headless"));
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("Usage: FxMcpServer [--headless[=true|false]] <ApplicationClass> [args...]");
        }
        String className = arguments.removeFirst();
        Class<? extends Application> applicationClass = Class
                .forName(className.contains(".") ? className : "com.example.javafxdemo." + className)
                .asSubclass(Application.class);

        System.setProperty("testfx.robot", "glass");
        if (headless) {
            System.setProperty("testfx.headless", "true");
            System.setProperty("glass.platform", "Monocle");
            System.setProperty("monocle.platform", "Headless");
            System.setProperty("prism.order", "sw");
        }
        launcher = () -> {
            FxToolkit.registerPrimaryStage(); // starts JavaFX; TestFX makes this stage UNDECORATED
            FxToolkit.registerStage(Stage::new); // so give the application a decorated stage, as a normal launch does
            FxToolkit.setupApplication(applicationClass, arguments.toArray(String[]::new));
            System.err.println("FxMcpServer: " + applicationClass.getSimpleName() + " running on "
                    + onFx(() -> Class.forName("com.sun.glass.ui.Application").getMethod("GetApplication")
                    .invoke(null).getClass().getSimpleName()));
            return null;
        };

        new FxMcpServer().serve(protocolOut, applicationClass.getSimpleName());
    }

    private void serve(PrintStream protocolOut, String applicationName) {
        var transport = new StdioServerTransportProvider(McpJsonDefaults.getMapper(), System.in, protocolOut);
        McpServer.sync(transport)
                .serverInfo("fx-mcp-" + applicationName, "1.0")
                .instructions("Drives the JavaFX application " + applicationName + ". Start with fx_snapshot, "
                        + "address controls by their fx:id, check fx_snapshot or fx_screenshot after each action. "
                        + "styleClass in fx_snapshot shows application states such as invalid.")
                .capabilities(ServerCapabilities.builder().tools(true).build())
                .tools(
                        tool("fx_snapshot", "Controls with their fx:id, type, text and state, plus open windows "
                                + "with their buttons", Map.of(), arguments -> text(onFx(this::snapshot))),
                        tool("fx_wait_for", "Wait up to " + WAIT_TIMEOUT_SECONDS + "s until a text appears in a "
                                        + "control, a window title or a dialog, e.g. after an action that takes time. "
                                        + "Returns fx_snapshot", Map.of("text", Map.of("type", "string")),
                                arguments -> waitFor((String) arguments.get("text"))),
                        tool("fx_wait_for_style", "Wait up to " + WAIT_TIMEOUT_SECONDS + "s until a control or its "
                                        + "graphic has a style class, e.g. invalid on a rejected field or "
                                        + "success-tick on a message. Returns fx_snapshot",
                                Map.of("id", ID_SCHEMA, "styleClass", Map.of("type", "string")),
                                arguments -> waitForStyle((String) arguments.get("id"),
                                        (String) arguments.get("styleClass"))),
                        tool("fx_screenshot", "PNG screenshot of the most recently opened window, e.g. an open dialog",
                                Map.of(),
                                arguments -> screenshot()),
                        tool("fx_click", "Click a control with the mouse", Map.of("id", ID_SCHEMA),
                                arguments -> click(control(arguments, "id"))),
                        tool("fx_set_text", "Replace the text of a text field by typing it",
                                Map.of("id", ID_SCHEMA, "text", Map.of("type", "string")),
                                arguments -> setText(control(arguments, "id"), (String) arguments.get("text"))),
                        tool("fx_drag", "Drag a control with the mouse and drop it on another control",
                                Map.of("source", ID_SCHEMA, "target", ID_SCHEMA),
                                arguments -> drag(control(arguments, "source"), control(arguments, "target"))),
                        tool("fx_click_dialog_button", "Click a dialog button by its ButtonBar.ButtonData, "
                                        + "e.g. OK_DONE or CANCEL_CLOSE (dialog buttons have no fx:id)",
                                Map.of("buttonData", Map.of("type", "string")),
                                arguments -> click(dialogButton((String) arguments.get("buttonData")))),
                        tool("fx_close", "Close the application and stop this server", Map.of(), arguments -> close()))
                .build();
    }

    private static SyncToolSpecification tool(String name, String description, Map<String, Object> properties,
                                              Function<Map<String, Object>, CallToolResult> action) {
        Map<String, Object> schema = Map.of("type", "object", "properties", properties,
                "required", List.copyOf(properties.keySet()));
        return SyncToolSpecification.builder()
                .tool(Tool.builder().name(name).description(description).inputSchema(schema).build())
                .callHandler((exchange, request) -> {
                    try {
                        if (!name.equals("fx_close")) {
                            launchOnce();
                        }
                        return action.apply(request.arguments());
                    } catch (Exception exception) {
                        exception.printStackTrace();
                        String message = exception.getMessage() != null ? exception.getMessage() : exception.toString();
                        return CallToolResult.builder().addTextContent(message).isError(true).build();
                    }
                })
                .build();
    }

    // Actions: FxRobot moves the mouse and types like a user, so it must not run on the FX thread

    private CallToolResult click(Node node) {
        requireUsable(node);
        robot.clickOn(node);
        return text(onFx(() -> describeNode(node)));
    }

    private CallToolResult setText(Node node, String text) {
        if (!(node instanceof TextInputControl)) {
            throw new IllegalArgumentException(node.getId() + " does not accept text");
        }
        requireUsable(node);
        robot.clickOn(node);
        awaitFocus(node); // FxRobot types into the focused window
        robot.push(KeyCode.SHORTCUT, KeyCode.A).push(KeyCode.BACK_SPACE);
        if (!text.isEmpty()) {
            robot.write(text);
        }
        return text(onFx(() -> describeNode(node)));
    }

    private CallToolResult drag(Node source, Node target) {
        requireUsable(source);
        requireUsable(target);
        robot.drag(source, MouseButton.PRIMARY).dropTo(target);
        return text(onFx(() -> "{\"source\":" + describeNode(source) + ",\"target\":" + describeNode(target) + "}"));
    }

    private CallToolResult waitFor(String text) {
        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_SECONDS * 1000L;
        while (!onFx(() -> visibleTexts().stream().anyMatch(visible -> visible.contains(text)))) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("\"" + text + "\" did not appear within " + WAIT_TIMEOUT_SECONDS + "s");
            }
            sleep(100);
        }
        return text(onFx(this::snapshot));
    }

    private CallToolResult waitForStyle(String id, String styleClass) {
        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_SECONDS * 1000L;
        while (!onFx(() -> showingNodes().stream().filter(node -> id.equals(node.getId()))
                .anyMatch(node -> styleClasses(node).contains(styleClass)
                        || graphicStyleClasses(node).contains(styleClass)))) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException(id + " did not get style class " + styleClass + " within "
                        + WAIT_TIMEOUT_SECONDS + "s");
            }
            sleep(100);
        }
        return text(onFx(this::snapshot));
    }

    private CallToolResult close() {
        Thread exit = new Thread(() -> {
            sleep(200); // let the response reach the client first
            Platform.exit();
            System.exit(0);
        });
        exit.start();
        return text("{\"closing\":true}");
    }

    // On a real desktop the robot's click activates the window, which can take a moment
    private void awaitFocus(Node node) {
        Window window = onFx(() -> node.getScene().getWindow());
        for (int attempt = 0; attempt < 30 && !onFx(window::isFocused); attempt++) {
            sleep(100);
        }
        if (!onFx(window::isFocused)) {
            throw new IllegalStateException("The window of " + node.getId() + " did not get the focus. On macOS, "
                    + "grant Accessibility permission to the app that starts this server, or use --headless");
        }
    }

    private void requireUsable(Node node) {
        if (onFx(() -> !node.isVisible() || node.isDisabled())) {
            throw new IllegalStateException(node.getId() + " is hidden or disabled");
        }
        // The robot clicks screen coordinates: another window on top (e.g. a second app under test) would get the click
        onFx(() -> {
            node.getScene().getWindow().requestFocus();
            return null;
        });
    }

    // Lookup

    private Node control(Map<String, Object> arguments, String key) {
        String id = (String) arguments.get(key);
        return onFx(() -> showingNodes().stream().filter(node -> id.equals(node.getId())).findFirst())
                .orElseThrow(() -> new NoSuchElementException("No control with fx:id " + id));
    }

    private Node dialogButton(String buttonData) {
        return onFx(() -> showingNodes().stream()
                .filter(node -> node instanceof ButtonBase button && button.isVisible()
                        && ButtonBar.getButtonData(button) != null
                        && ButtonBar.getButtonData(button).name().equals(buttonData))
                .findFirst())
                .orElseThrow(() -> new NoSuchElementException("No visible dialog button " + buttonData));
    }

    private static List<Window> showingWindows() {
        return Window.getWindows().stream().filter(Window::isShowing).filter(w -> w.getScene() != null).toList();
    }

    private static List<Node> showingNodes() {
        return showingWindows().stream().flatMap(window -> descendants(window.getScene().getRoot()).stream()).toList();
    }

    private static List<String> visibleTexts() {
        List<String> texts = new ArrayList<>();
        for (Window window : showingWindows()) {
            if (window instanceof Stage stage) {
                texts.add(Objects.toString(stage.getTitle(), ""));
            }
            if (window.getScene().getRoot() instanceof DialogPane pane) {
                texts.add(Objects.toString(pane.getHeaderText(), ""));
                texts.add(Objects.toString(pane.getContentText(), ""));
            }
            for (Node node : descendants(window.getScene().getRoot())) {
                if (node instanceof TextInputControl textInput) {
                    texts.add(Objects.toString(textInput.getText(), ""));
                } else if (node instanceof Labeled labeled) {
                    texts.add(Objects.toString(labeled.getText(), ""));
                }
            }
        }
        return texts;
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

    // Snapshot and screenshot

    private String snapshot() {
        List<Node> controls = showingNodes().stream()
                .filter(node -> node.getId() != null)
                .sorted(Comparator.comparing(Node::getId))
                .toList();
        StringJoiner json = new StringJoiner(",", "{\"controls\":{", "}");
        controls.forEach(node -> json.add(quote(node.getId()) + ":" + describeNode(node)));

        StringJoiner windows = new StringJoiner(",", ",\"windows\":[", "]}");
        showingWindows().stream()
                .sorted(Comparator.comparing(window -> window instanceof Stage stage ? stage.getTitle() : ""))
                .forEach(window -> windows.add(describeWindow(window)));
        return json + windows.toString();
    }

    private static String describeWindow(Window window) {
        DialogPane dialog = window.getScene().getRoot() instanceof DialogPane pane ? pane : null;
        StringBuilder json = new StringBuilder("{\"type\":")
                .append(quote(dialog != null ? "Dialog" : window.getClass().getSimpleName()));
        if (window instanceof Stage stage) {
            json.append(",\"title\":").append(quote(stage.getTitle()));
        }
        if (dialog != null) {
            json.append(",\"headerText\":").append(quote(dialog.getHeaderText()))
                    .append(",\"contentText\":").append(quote(dialog.getContentText()));
        }
        StringJoiner buttons = new StringJoiner(",", ",\"buttons\":[", "]}");
        descendants(window.getScene().getRoot()).stream()
                .filter(node -> node instanceof ButtonBase && node.isVisible())
                .forEach(button -> buttons.add(describeNode(button)));
        return json.append(buttons).toString();
    }

    private static String describeNode(Node node) {
        StringBuilder json = new StringBuilder("{\"type\":")
                .append(quote(node.getClass().getSimpleName()))
                .append(",\"id\":").append(quote(node.getId()))
                .append(",\"visible\":").append(node.isVisible())
                .append(",\"disabled\":").append(node.isDisabled())
                .append(",\"dragSource\":").append(DragDropSupport.isDragSource(node))
                .append(",\"dropTarget\":").append(DragDropSupport.isDropTarget(node));
        if (node instanceof TextInputControl textInput) {
            json.append(",\"text\":").append(quote(textInput.getText()));
        } else if (node instanceof Labeled labeled) {
            json.append(",\"text\":").append(quote(labeled.getText()));
        }
        if (node instanceof ButtonBase button && ButtonBar.getButtonData(button) != null) {
            json.append(",\"buttonData\":").append(quote(ButtonBar.getButtonData(button).name()));
        }
        // only classes the application added, such as invalid, not the ones every control has (button, label, ...)
        if (!styleClasses(node).isEmpty()) {
            json.append(",\"styleClass\":").append(quoteAll(styleClasses(node)));
        }
        if (!graphicStyleClasses(node).isEmpty()) {
            json.append(",\"graphicStyleClass\":").append(quoteAll(graphicStyleClasses(node)));
        }
        return json.append('}').toString();
    }

    private static final Map<Class<?>, List<String>> DEFAULT_STYLE_CLASSES = new HashMap<>();

    // Must run on the FX thread: it creates a JavaFX node of the same type to learn its default classes; application
    // classes are not created, since their constructors may have side effects, so all their classes are reported
    private static List<String> styleClasses(Node node) {
        List<String> defaults = DEFAULT_STYLE_CLASSES.computeIfAbsent(node.getClass(), type -> {
            if (!type.getName().startsWith("javafx.")) {
                return List.of();
            }
            try {
                return List.copyOf(((Node) type.getConstructor().newInstance()).getStyleClass());
            } catch (ReflectiveOperationException exception) {
                return List.of();
            }
        });
        return node.getStyleClass().stream().filter(styleClass -> !defaults.contains(styleClass)).toList();
    }

    private static List<String> graphicStyleClasses(Node node) {
        return node instanceof Labeled labeled && labeled.getGraphic() != null
                ? styleClasses(labeled.getGraphic()) : List.of();
    }

    private static String quoteAll(List<String> values) {
        StringJoiner json = new StringJoiner(",", "[", "]");
        values.forEach(value -> json.add(quote(value)));
        return json.toString();
    }

    private CallToolResult screenshot() {
        byte[] png = onFx(() -> {
            // Window.getWindows() lists windows in the order they were shown; a dialog comes after its owner
            List<Window> windows = showingWindows();
            if (windows.isEmpty()) {
                throw new IllegalStateException("No visible JavaFX window");
            }
            Window window = windows.getLast();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(SwingFXUtils.fromFXImage(window.getScene().snapshot(null), null), "png", output);
            return output.toByteArray();
        });
        return CallToolResult.builder()
                .addContent(new ImageContent(null, Base64.getEncoder().encodeToString(png), "image/png"))
                .build();
    }

    // Helpers

    private static CallToolResult text(String json) {
        return CallToolResult.builder().addTextContent(json).build();
    }

    private static <T> T onFx(Callable<T> action) {
        if (Platform.isFxApplicationThread()) {
            try {
                return action.call();
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        try {
            return task.get(FX_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            throw exception.getCause() instanceof RuntimeException runtime
                    ? runtime : new IllegalStateException(exception.getCause());
        } catch (TimeoutException exception) {
            throw new IllegalStateException("JavaFX thread did not respond within " + FX_TIMEOUT_SECONDS + "s");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static synchronized void launchOnce() throws Exception {
        if (!launched) {
            launcher.call();
            launched = true;
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
        for (char character : value.toCharArray()) {
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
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
