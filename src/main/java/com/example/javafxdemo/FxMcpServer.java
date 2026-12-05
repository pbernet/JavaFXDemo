package com.example.javafxdemo;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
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
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final McpJsonMapper JSON = McpJsonDefaults.getMapper();
    // Tool calls a trail consists of: actions and the waits that check their effect, not reads such as fx_snapshot
    private static final Set<String> TRAIL_STEPS = Set.of("fx_click", "fx_set_text", "fx_drag",
            "fx_click_dialog_button", "fx_wait_for", "fx_wait_for_count", "fx_wait_for_style");
    // ${windowCode}, ${windowCode+10}, ${today:dd.MM.yyyy}, ${today+2:dd.MM.yyyy}
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(\\w+)(?:([+-])(\\d+))?(?::([^}]+))?}");

    // -Dfx.trail=<path>: the recorder appends every successful trail step of this run there
    private static Path trailLog;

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
        Class<? extends Application> applicationClass = applicationClass(arguments.removeFirst());

        System.setProperty("testfx.robot", "glass");
        if (headless) {
            useHeadless();
        }
        String trail = System.getProperty("fx.trail", "");
        if (!trail.isBlank()) {
            trailLog = Path.of(trail);
            Files.createDirectories(trailLog.toAbsolutePath().getParent());
        }
        launcher = () -> {
            launch(applicationClass, arguments.toArray(String[]::new));
            return null;
        };

        new FxMcpServer(applicationClass.getSimpleName()).serve(protocolOut);
    }

    static Class<? extends Application> applicationClass(String className) throws ClassNotFoundException {
        return Class.forName(className.contains(".") ? className : "com.example.javafxdemo." + className)
                .asSubclass(Application.class);
    }

    static void useHeadless() {
        System.setProperty("testfx.headless", "true");
        System.setProperty("glass.platform", "Monocle");
        System.setProperty("monocle.platform", "Headless");
        System.setProperty("prism.order", "sw");
    }

    /**
     * Starts JavaFX on the first call and the application on every call; also used by ReplayTest.
     */
    static Application launch(Class<? extends Application> applicationClass, String[] args) throws Exception {
        FxToolkit.registerPrimaryStage(); // starts JavaFX; TestFX makes this stage UNDECORATED
        FxToolkit.registerStage(Stage::new); // so give the application a decorated stage, as a normal launch does
        Application application = FxToolkit.setupApplication(applicationClass, args);
        System.err.println("FxMcpServer: " + applicationClass.getSimpleName() + " running on "
                + onFx(() -> Class.forName("com.sun.glass.ui.Application").getMethod("GetApplication")
                .invoke(null).getClass().getSimpleName()));
        return application;
    }

    private final String applicationName;
    private final Path defaultTrail;
    private final Map<String, Function<Map<String, Object>, CallToolResult>> actions = new HashMap<>();
    private final List<SyncToolSpecification> tools;

    FxMcpServer(String applicationName) {
        this.applicationName = applicationName;
        // a trail belongs to an application and, for the beacon game, a lander profile
        defaultTrail = Path.of(".trails", applicationName, System.getProperty("lander.profile", "default") + ".jsonl");
        tools = List.of(
                        tool("fx_snapshot", "Controls with their fx:id, type, text and state, plus open windows "
                                + "with their buttons", Map.of(), arguments -> text(onFx(this::snapshot))),
                        tool("fx_wait_for", "Wait up to " + WAIT_TIMEOUT_SECONDS + "s until a text appears in a "
                                        + "control, a window title or a dialog, e.g. after an action that takes time. "
                                        + "Returns fx_snapshot", Map.of("text", Map.of("type", "string")),
                                arguments -> waitFor((String) arguments.get("text"), 1)),
                tool("fx_wait_for_count", "Like fx_wait_for, but waits until the text occurs at least count "
                                + "times, e.g. the second identical error in a log. Returns fx_snapshot",
                        Map.of("text", Map.of("type", "string"), "count", Map.of("type", "integer")),
                        arguments -> waitFor((String) arguments.get("text"),
                                ((Number) arguments.get("count")).intValue())),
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
                tool("fx_replay", "Replay a saved trail without thinking: runs its steps (fx tool calls, "
                                + "capture steps, ${variable} and ${today:dd.MM.yyyy} placeholders) and stops "
                                + "at the first step that fails. Returns PASSED, or the failing step with its "
                                + "error and fx_snapshot, so you can continue live from there. This server's "
                                + "trail: " + defaultTrail, Map.of("trail", Map.of("type", "string",
                                "description", "Path of the trail, e.g. " + defaultTrail)),
                        arguments -> text(replay(Path.of((String) arguments.get("trail"))).report())),
                tool("fx_close", "Close the application and stop this server", Map.of(), arguments -> close()));
    }

    private void serve(PrintStream protocolOut) {
        var transport = new StdioServerTransportProvider(JSON, System.in, protocolOut);
        McpServer.sync(transport)
                .serverInfo("fx-mcp-" + applicationName, "1.0")
                .instructions("Drives the JavaFX application " + applicationName + ". Start with fx_snapshot, "
                        + "address controls by their fx:id, check fx_snapshot or fx_screenshot after each action. "
                        + "styleClass in fx_snapshot shows application states such as invalid. "
                        + (trailLog != null ? "Successful actions and waits are recorded to " + trailLog
                        + " (raw log of this run). " : "")
                        + "If " + defaultTrail + " exists, call fx_replay with it first.")
                .capabilities(ServerCapabilities.builder().tools(true).build())
                .tools(tools)
                .build();
    }

    private SyncToolSpecification tool(String name, String description, Map<String, Object> properties,
                                       Function<Map<String, Object>, CallToolResult> action) {
        actions.put(name, action);
        Map<String, Object> schema = Map.of("type", "object", "properties", properties,
                "required", List.copyOf(properties.keySet()));
        return SyncToolSpecification.builder()
                .tool(Tool.builder().name(name).description(description).inputSchema(schema).build())
                .callHandler((exchange, request) -> {
                    try {
                        if (!name.equals("fx_close")) {
                            launchOnce();
                        }
                        CallToolResult result = action.apply(request.arguments());
                        if (TRAIL_STEPS.contains(name)) {
                            record(name, request.arguments());
                        }
                        return result;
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

    private CallToolResult waitFor(String text, int count) {
        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_SECONDS * 1000L;
        while (onFx(() -> visibleTexts().stream().mapToInt(visible -> occurrences(visible, text)).sum()) < count) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("\"" + text + "\" did not appear " + (count > 1 ? count + " times " : "")
                        + "within " + WAIT_TIMEOUT_SECONDS + "s");
            }
            sleep(100);
        }
        return text(onFx(this::snapshot));
    }

    private static int occurrences(String visible, String text) {
        int count = 0;
        for (int index = visible.indexOf(text); index >= 0; index = visible.indexOf(text, index + text.length())) {
            count++;
        }
        return count;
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

    // Trails: record once, replay without the model (see Plan_replay.md)

    record ReplayResult(boolean passed, String report) {
    }

    /**
     * Runs the trail's steps through the same actions as the tools and stops at the first step that fails.
     */
    ReplayResult replay(Path trail) {
        List<String> steps;
        try {
            steps = Files.readAllLines(trail).stream().filter(line -> !line.isBlank()).toList();
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot read trail " + trail, exception);
        }
        Map<String, String> variables = new LinkedHashMap<>();
        long started = System.currentTimeMillis();
        for (int index = 0; index < steps.size(); index++) {
            String step = steps.get(index);
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> parsed = JSON.readValue(step, Map.class);
                String tool = (String) parsed.get("tool");
                @SuppressWarnings("unchecked")
                Map<String, Object> arguments = resolve((Map<String, Object>) parsed.get("args"), variables);
                if (tool.equals("capture")) {
                    capture(arguments, variables);
                } else if (TRAIL_STEPS.contains(tool)) {
                    awaitUsable(arguments);
                    actions.get(tool).apply(arguments);
                } else {
                    throw new IllegalArgumentException("Not a trail step: " + tool);
                }
                record(step); // as written, with its placeholders: the raw log stays replayable after a hand-off
            } catch (Exception exception) {
                String snapshot;
                try {
                    snapshot = onFx(this::snapshot);
                } catch (RuntimeException snapshotFailure) {
                    snapshot = "unavailable: " + snapshotFailure.getMessage();
                }
                return new ReplayResult(false, "STOPPED at step " + (index + 1) + " of " + steps.size() + " of "
                        + trail + ": " + step + "\nError: " + Objects.toString(exception.getMessage(), exception.toString())
                        + "\nSteps 1 to " + index + " passed. Captured: " + variables
                        + "\nThe application no longer matches the trail: continue live from this step.\nfx_snapshot: "
                        + snapshot);
            }
        }
        return new ReplayResult(true, "PASSED: " + steps.size() + " steps of " + trail + " in "
                + (System.currentTimeMillis() - started) / 1000 + "s. Captured: " + variables);
    }

    // A wait can pass on the reply's log line a moment before the application enables the next button again; an agent
    // waits by reading the snapshot, the replay waits here until the step's controls are usable (or times out)
    private void awaitUsable(Map<String, Object> arguments) {
        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_SECONDS * 1000L;
        for (String key : List.of("id", "source", "target")) {
            if (arguments.get(key) instanceof String id) {
                while (onFx(() -> showingNodes().stream().filter(node -> id.equals(node.getId()))
                        .noneMatch(node -> node.isVisible() && !node.isDisabled()))
                        && System.currentTimeMillis() < deadline) {
                    sleep(100);
                }
            }
        }
    }

    // capture step: {"id":"telemetryLabel","regex":"Window code (\\d+)","as":"windowCode"} keeps group 1 (or the match)
    private void capture(Map<String, Object> arguments, Map<String, String> variables) {
        Node node = control(arguments, "id");
        String text = onFx(() -> node instanceof TextInputControl input ? input.getText()
                : node instanceof Labeled labeled ? labeled.getText() : null);
        Matcher matcher = Pattern.compile((String) arguments.get("regex")).matcher(Objects.toString(text, ""));
        if (!matcher.find()) {
            throw new IllegalStateException("/" + arguments.get("regex") + "/ not found in " + node.getId() + ": "
                    + quote(text));
        }
        variables.put((String) arguments.get("as"), matcher.groupCount() > 0 ? matcher.group(1) : matcher.group());
    }

    private static Map<String, Object> resolve(Map<String, Object> arguments, Map<String, String> variables) {
        Map<String, Object> resolved = new LinkedHashMap<>(arguments);
        resolved.replaceAll((key, value) -> value instanceof String text
                ? PLACEHOLDER.matcher(text).replaceAll(match -> Matcher.quoteReplacement(placeholder(match, variables)))
                : value);
        return resolved;
    }

    private static String placeholder(MatchResult match, Map<String, String> variables) {
        String name = match.group(1);
        long offset = match.group(3) == null ? 0 : Long.parseLong(match.group(3)) * ("-".equals(match.group(2)) ? -1 : 1);
        if (name.equals("today")) {
            String format = match.group(4) != null ? match.group(4) : "yyyy-MM-dd";
            return LocalDate.now().plusDays(offset).format(DateTimeFormatter.ofPattern(format));
        }
        String value = variables.get(name);
        if (value == null) {
            throw new IllegalStateException("${" + name + "} has not been captured; add a capture step before it");
        }
        return offset == 0 ? value : String.valueOf(Long.parseLong(value) + offset);
    }

    private static void record(String tool, Map<String, Object> arguments) throws IOException {
        if (trailLog != null) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("tool", tool);
            step.put("args", arguments);
            record(JSON.writeValueAsString(step));
        }
    }

    // One raw log per run: the first step of this server replaces the previous run's log. Not at startup, since MCP
    // clients restart the server after fx_close, which would erase the log before the agent saves its trail
    private static boolean recording;

    private static synchronized void record(String step) {
        if (trailLog != null) {
            try {
                Files.writeString(trailLog, step + "\n", StandardOpenOption.CREATE, recording
                        ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
                recording = true;
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }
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
