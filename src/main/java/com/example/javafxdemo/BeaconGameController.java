package com.example.javafxdemo;

import com.example.javafxdemo.LinkView.Answer;
import com.example.javafxdemo.LinkView.State;
import com.example.javafxdemo.service.LunarLinkClient;
import com.example.javafxdemo.service.LunarLinkClient.Reply;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * The beacon game: steps 1–4 are puzzles, then Step 5 syncs the beacon with a flaky lunar lander over HTTP.
 */
public class BeaconGameController {
    private static final int POWER_TARGET = 10;
    private static final long MAX_TELEMETRY_AGE_SECONDS = 10;
    private static final DateTimeFormatter LAUNCH_DATE = DateTimeFormatter.ofPattern("dd.MM.uuuu")
            .withResolverStyle(ResolverStyle.STRICT);

    @FXML
    private TextField callSignField;
    @FXML
    private Button registerButton;
    @FXML
    private HBox stepTracker;
    @FXML
    private Label powerLabel;
    @FXML
    private ProgressBar powerBar;
    @FXML
    private Label missionStatusLabel;
    @FXML
    private Label interactionCountLabel;
    @FXML
    private Button addTwoButton;
    @FXML
    private Button addThreeButton;
    @FXML
    private Button doubleButton;
    @FXML
    private Button resetPowerButton;
    @FXML
    private Label codeClueLabel;
    @FXML
    private TextField accessCodeField;
    @FXML
    private Button verifyCodeButton;
    @FXML
    private Label launchClueLabel;
    @FXML
    private TextField launchDateField;
    @FXML
    private Button launchButton;
    @FXML
    private Label alignmentClueLabel;
    @FXML
    private Label alignmentStatusLabel;
    @FXML
    private Label orionModule;
    @FXML
    private Label pulseModule;
    @FXML
    private Label novaModule;
    @FXML
    private Label forwardBay;
    @FXML
    private Label centerBay;
    @FXML
    private Label rearBay;

    @FXML
    private LinkView linkView;
    @FXML
    private Label linkClueLabel;
    @FXML
    private Button connectButton;
    @FXML
    private Label linkStatusLabel;
    @FXML
    private Button refreshTelemetryButton;
    @FXML
    private Label telemetryLabel;
    @FXML
    private Label syncCodeClueLabel;
    @FXML
    private TextField dockingCodeField;
    @FXML
    private Button handoverButton;
    @FXML
    private Button checkStatusButton;
    @FXML
    private TextArea linkLog;

    private String callSign;
    private int interactionCount;
    private int power;
    private final Set<String> alignedModules = new HashSet<>();
    private LunarLinkClient lander;
    private String landerId;
    private int commandCount;
    private String unknownCommand;
    private Timeline countdown;
    private int countdownSeconds;
    private IntFunction<String> countdownText;
    private boolean statusLineGarbled;

    void connectTo(URI landerUri) {
        lander = new LunarLinkClient(landerUri);
    }

    /**
     * Hostile profile: the status line shows only noise, so the link log is the only reliable feedback.
     */
    void garbleStatusLine() {
        statusLineGarbled = true;
        missionStatusLabel.textProperty().addListener((observable, oldText, text) -> {
            if (!text.startsWith("MISSION COMPLETE") && text.chars().anyMatch(Character::isLetterOrDigit)) {
                missionStatusLabel.setText(garble(text));
            }
        });
        missionStatusLabel.setText(garble(missionStatusLabel.getText()));
    }

    private static String garble(String text) {
        String noise = "▒░▓█";
        StringBuilder garbled = new StringBuilder();
        text.codePoints().forEach(c -> garbled.append(Character.isWhitespace(c) ? (char) c
                : noise.charAt(ThreadLocalRandom.current().nextInt(noise.length()))));
        return garbled.toString();
    }

    /**
     * All three modules are connected: Step 5 starts.
     */
    private void onAlignmentComplete() {
        linkClueLabel.setText("Establish a link, read fresh telemetry (at most " + MAX_TELEMETRY_AGE_SECONDS + " s old) and "
                + "sync the beacon exactly once.");
        syncCodeClueLabel.setText("Sync code = window code + target power.");
        linkStatusLabel.setText("Link not established.");
        connectButton.setDisable(false);
        linkView.show(State.OFFLINE);
        missionStatusLabel.setText("Signal aligned. Link the beacon to the lunar lander.");
        tick(missionStatusLabel);
    }

    @FXML
    private void connect() {
        countInteraction();
        connectButton.setDisable(true);
        request("GET /lander/link", lander.get("/lander/link"), reply -> {
            if (reply.status() == 200) {
                stopCountdown();
                landerId = reply.field("lander");
                linkStatusLabel.setText("LINK UP — lander " + landerId);
                linkView.show(State.UP);
                tick(linkStatusLabel);
                refreshTelemetryButton.setDisable(false);
                checkStatusButton.setDisable(unknownCommand == null);
                missionStatusLabel.setText("Link established. Read fresh telemetry.");
                tick(missionStatusLabel);
                return;
            }
            connectButton.setDisable(false);
            if (reply.status() == 429) {
                startCountdown(reply.header("Retry-After", 5),
                        seconds -> "RATE LIMITED — wait " + seconds + " s before connecting again.",
                        "Rate limit over. Connect again.");
                linkView.show(State.RATE_LIMITED);
                missionStatusLabel.setText("The lander is limiting connection attempts.");
            } else if (reply.status() == 503) {
                linkStatusLabel.setText("Link failed: lander busy (503). Try again.");
                linkView.show(State.OFFLINE);
            } else {
                linkStatusLabel.setText("Link failed: unexpected answer " + reply.status() + ".");
            }
        }, error -> {
            connectButton.setDisable(false);
            linkProblem(error);
        });
    }

    @FXML
    private void refreshTelemetry() {
        countInteraction();
        refreshTelemetryButton.setDisable(true);
        request("GET /lander/telemetry", lander.get("/lander/telemetry"), reply -> {
            refreshTelemetryButton.setDisable(false);
            if (reply.status() == 503 && reply.headers().firstValue("X-Next-Contact").isPresent()) {
                linkDown();
                startCountdown(reply.header("X-Next-Contact", 15),
                        seconds -> "LINK DOWN — lander out of range. Next contact window in " + seconds + " s.",
                        "Contact window open. Connect again.");
                linkView.show(State.BLACKOUT);
                missionStatusLabel.setText("Loss of signal. Re-establish the link when the lander is back in range.");
                return;
            }
            if (reply.status() != 200) {
                missionStatusLabel.setText("Telemetry failed: unexpected answer " + reply.status() + ".");
                return;
            }
            long age = Math.max(0, (System.currentTimeMillis() - Long.parseLong(reply.field("timestamp"))) / 1000);
            boolean stale = age > MAX_TELEMETRY_AGE_SECONDS;
            telemetryLabel.setText("Alt " + reply.field("altitude") + " m | Fuel " + reply.field("fuel")
                    + " % | Window code " + reply.field("windowCode") + " | Age " + age + " s"
                    + (stale ? " — STALE (max " + MAX_TELEMETRY_AGE_SECONDS + " s)" : ""));
            dockingCodeField.setDisable(false);
            handoverButton.setDisable(false);
            missionStatusLabel.setText(stale ? "Telemetry is stale. Do not rely on its values."
                    : "Fresh telemetry received. Sync the beacon with the lander.");
            if (!stale) {
                tick(missionStatusLabel);
                linkView.show(State.UP);
            }
        }, error -> {
            refreshTelemetryButton.setDisable(false);
            linkProblem(error);
        });
    }

    @FXML
    private void handover() {
        countInteraction();
        String commandId = "CMD-" + ++commandCount;
        handoverButton.setDisable(true);
        request("POST /lander/commands/" + commandId,
                lander.post("/lander/commands/" + commandId, dockingCodeField.getText().trim()), reply -> {
                    handoverButton.setDisable(false);
                    if (reply.status() == 200) {
                        handedOver();
                        return;
                    }
                    switch (reply.field("error")) {
                        case "CODE_EXPIRED" -> {
                            missionStatusLabel.setText("Sync code expired. Use the window code from fresh telemetry.");
                            markInvalid(dockingCodeField);
                        }
                        case "DUPLICATE_BURN" -> {
                            unknownCommand = null;
                            checkStatusButton.setDisable(true);
                            dockingCodeField.setDisable(true);
                            handoverButton.setDisable(true);
                            telemetryLabel.setText("Telemetry outdated: the lander drifted.");
                            linkView.show(State.DRIFTED);
                            missionStatusLabel.setText("Duplicate burn detected: the lander drifted. Re-sync "
                                    + "required — read fresh telemetry and sync the beacon again.");
                        }
                        default -> {
                            missionStatusLabel.setText("Invalid sync code. Re-read the clue.");
                            markInvalid(dockingCodeField);
                        }
                    }
                }, error -> {
                    handoverButton.setDisable(false);
                    if (error instanceof HttpTimeoutException) {
                        unknownCommand = commandId;
                        checkStatusButton.setDisable(false);
                        linkView.show(State.UNKNOWN);
                        missionStatusLabel.setText("Sync OUTCOME UNKNOWN — command " + commandId
                                + " may or may not have reached the lander.");
                    } else {
                        linkProblem(error);
                    }
                });
    }

    @FXML
    private void checkStatus() {
        countInteraction();
        checkStatusButton.setDisable(true);
        request("GET /lander/commands/" + unknownCommand, lander.get("/lander/commands/" + unknownCommand), reply -> {
            if (reply.field("status").equals("EXECUTED")) {
                handedOver();
            } else {
                missionStatusLabel.setText("The lander has no record of " + unknownCommand
                        + ". Sync the beacon again.");
                unknownCommand = null;
                linkView.show(State.UP);
            }
        }, error -> {
            checkStatusButton.setDisable(false);
            linkProblem(error);
        });
    }

    private void handedOver() {
        unknownCommand = null;
        refreshTelemetryButton.setDisable(true);
        dockingCodeField.setDisable(true);
        handoverButton.setDisable(true);
        checkStatusButton.setDisable(true);
        linkStatusLabel.setText("SYNC CONFIRMED — lander " + landerId);
        tick(linkStatusLabel);
        linkView.show(State.SYNCED);
        completeStep(5);
        launchClueLabel.setText("The launch window is today: enter today's date (dd.MM.yyyy), then launch.");
        launchDateField.setDisable(false);
        launchButton.setDisable(false);
        missionStatusLabel.setText("Beacon synced with lander " + landerId + ". Enter the launch date and launch.");
        tick(missionStatusLabel);
    }

    private void linkProblem(Throwable error) {
        if (error instanceof ConnectException) {
            linkDown();
            if (countdown == null) {
                linkStatusLabel.setText("LINK DOWN — connection refused. Try connecting again.");
                linkView.show(State.OFFLINE);
            }
        } else if (error instanceof HttpTimeoutException) {
            missionStatusLabel.setText("No answer from the lander within " + LunarLinkClient.TIMEOUT.toSeconds()
                    + " s. Try again.");
        } else {
            missionStatusLabel.setText("Link error: " + error);
        }
    }

    private void linkDown() {
        connectButton.setDisable(false);
        refreshTelemetryButton.setDisable(true);
        dockingCodeField.setDisable(true);
        handoverButton.setDisable(true);
        checkStatusButton.setDisable(true);
    }

    private void startCountdown(int seconds, IntFunction<String> text, String doneText) {
        stopCountdown();
        countdownSeconds = seconds;
        countdownText = text;
        linkStatusLabel.setText(text.apply(seconds));
        countdown = new Timeline(new KeyFrame(Duration.seconds(1), event ->
                linkStatusLabel.setText(countdownText.apply(--countdownSeconds))));
        countdown.setCycleCount(seconds);
        countdown.setOnFinished(event -> {
            countdown = null;
            linkStatusLabel.setText(doneText);
            linkView.show(State.OFFLINE);
        });
        countdown.play();
    }

    private void stopCountdown() {
        if (countdown != null) {
            countdown.stop();
            countdown = null;
        }
    }

    private void request(String description, CompletableFuture<Reply> call, Consumer<Reply> onReply,
                         Consumer<Throwable> onError) {
        linkView.send();
        call.whenComplete((reply, error) -> Platform.runLater(() -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error;
                log(description + " → " + describe(cause));
                linkView.answer(error instanceof HttpTimeoutException ? Answer.LOST : Answer.ERROR);
                onError.accept(cause);
            } else {
                log(description + " → " + reply.status() + "  " + compact(reply.body()));
                linkView.answer(reply.status() == 200 ? Answer.OK : Answer.ERROR);
                onReply.accept(reply);
            }
        }));
    }

    private static String describe(Throwable error) {
        if (error instanceof HttpTimeoutException) {
            return "timeout after " + LunarLinkClient.TIMEOUT.toSeconds() + " s";
        }
        if (error instanceof ConnectException) {
            return "connection refused";
        }
        return error.toString();
    }

    /**
     * Flat JSON as one short line: {"lander":"EAGLE-7","fuel":64} becomes lander=EAGLE-7 fuel=64.
     */
    private static String compact(String json) {
        return json.replaceAll("[{}\"]", "").replace(":", "=").replace(",", " ");
    }

    private void log(String line) {
        // no newline after the last entry, so the last five entries fill the five visible rows
        linkLog.appendText((linkLog.getText().isEmpty() ? "" : "\n") + LocalTime.now().truncatedTo(ChronoUnit.SECONDS)
                + "  " + line);
    }

    @FXML
    private void initialize() {
        // a new text replaces the message: its tick goes, and an edited field loses its red mark
        for (Label label : new Label[]{missionStatusLabel, alignmentStatusLabel, linkStatusLabel, launchClueLabel}) {
            label.textProperty().addListener((observable, oldText, text) -> label.setGraphic(null));
        }
        for (TextField field : new TextField[]{callSignField, accessCodeField, dockingCodeField, launchDateField}) {
            field.textProperty().addListener((observable, oldText, text) -> field.getStyleClass().remove("invalid"));
        }
        DragDropSupport.configureDragSource(orionModule, "ORION");
        DragDropSupport.configureDragSource(pulseModule, "PULSE");
        DragDropSupport.configureDragSource(novaModule, "NOVA");
        DragDropSupport.configureDropTarget(forwardBay,
                module -> alignModule(module, "ORION", forwardBay));
        DragDropSupport.configureDropTarget(centerBay,
                module -> alignModule(module, "PULSE", centerBay));
        DragDropSupport.configureDropTarget(rearBay,
                module -> alignModule(module, "NOVA", rearBay));
    }

    @FXML
    private void registerCallSign() {
        countInteraction();
        String enteredCallSign = callSignField.getText().trim();
        if (enteredCallSign.isEmpty()) {
            missionStatusLabel.setText("A call sign is required before the console can be used.");
            markInvalid(callSignField);
            return;
        }

        callSign = enteredCallSign;
        callSignField.setDisable(true);
        registerButton.setDisable(true);
        completeStep(1);
        setPowerControlsDisabled(false);
        missionStatusLabel.setText("Operator registered. Restore the beacon to exactly 10 power units.");
        tick(missionStatusLabel);
    }

    @FXML
    private void addTwoPower() {
        countInteraction();
        changePower(power + 2);
    }

    @FXML
    private void addThreePower() {
        countInteraction();
        changePower(power + 3);
    }

    @FXML
    private void doublePower() {
        countInteraction();
        changePower(power * 2);
    }

    @FXML
    private void resetPower() {
        countInteraction();
        power = 0;
        updatePowerLabel();
        missionStatusLabel.setText("Power reset. Restore the beacon to exactly 10 power units.");
    }

    @FXML
    private void verifyCode() {
        countInteraction();
        int expectedCode = POWER_TARGET * 4 + callSign.length();
        if (accessCodeField.getText().trim().equals(Integer.toString(expectedCode))) {
            accessCodeField.setDisable(true);
            verifyCodeButton.setDisable(true);
            unlockAlignmentControls();
            completeStep(3);
            alignmentClueLabel.setText("Route the lowest frequency forward, the middle frequency to center, "
                    + "and the highest frequency to the rear.");
            alignmentStatusLabel.setText("Drag each signal module to the correct bay.");
            missionStatusLabel.setText("Access granted. Align all three signal modules.");
            tick(missionStatusLabel);
        } else {
            missionStatusLabel.setText("Access denied. Re-read the clue and try again.");
            markInvalid(accessCodeField);
        }
    }

    @FXML
    private void launchBeacon() {
        countInteraction();
        LocalDate today = LocalDate.now();
        LocalDate launchDate;
        try {
            launchDate = LocalDate.parse(launchDateField.getText().trim(), LAUNCH_DATE);
        } catch (DateTimeParseException exception) {
            launchClueLabel.setText("Launch date not understood: use the format dd.MM.yyyy.");
            markInvalid(launchDateField);
            return;
        }
        if (!launchDate.equals(today)) {
            launchClueLabel.setText("Launch date is in the " + (launchDate.isBefore(today) ? "past" : "future")
                    + ". The launch window is today: enter today's date (dd.MM.yyyy).");
            markInvalid(launchDateField);
            return;
        }
        launchDateField.setDisable(true);
        launchButton.setDisable(true);
        launchClueLabel.setText("Launch date accepted.");
        tick(launchClueLabel);
        linkView.show(State.LAUNCHED);
        missionStatusLabel.setText("MISSION COMPLETE — Beacon launched by " + callSign + " at "
                + LocalTime.now().truncatedTo(ChronoUnit.SECONDS) + " on " + today.format(LAUNCH_DATE)
                + ", synced with lander " + landerId);
        tick(missionStatusLabel);
    }


    /**
     * Shows a green tick in front of a success message; the garbled status line of {@code hostile} gets none until
     * MISSION COMPLETE.
     */
    private void tick(Label label) {
        if (label == missionStatusLabel && statusLineGarbled && !label.getText().startsWith("MISSION COMPLETE")) {
            return;
        }
        SVGPath tick = new SVGPath();
        tick.setContent("M1 7 L5 11 L13 2");
        tick.getStyleClass().add("success-tick");
        label.setGraphic(tick);
    }

    /**
     * Marks a field red until its text changes.
     */
    private static void markInvalid(TextField field) {
        if (!field.getStyleClass().contains("invalid")) {
            field.getStyleClass().add("invalid");
        }
    }

    /**
     * Counts every action the game receives, accepted or rejected: button presses and module drops on a bay. Typing
     * is not counted, so humans typing key by key and agents setting a whole field compare fairly. Launch is the last
     * enabled control, so the count is final at MISSION COMPLETE.
     */
    private void countInteraction() {
        interactionCountLabel.setText("Interactions: " + ++interactionCount);
    }

    private void changePower(int newPower) {
        if (newPower > POWER_TARGET) {
            missionStatusLabel.setText("Power overload avoided. Use Reset and try a different sequence.");
            flash(powerBar, "overload");
            return;
        }

        power = newPower;
        updatePowerLabel();
        if (power == POWER_TARGET) {
            setPowerControlsDisabled(true);
            completeStep(2);
            codeClueLabel.setText("Access code = (target power × 4) + number of characters in your call sign.");
            accessCodeField.setDisable(false);
            verifyCodeButton.setDisable(false);
            missionStatusLabel.setText("Power restored. Calculate and verify the access code.");
            tick(missionStatusLabel);
        } else {
            missionStatusLabel.setText("Power changed. Reach exactly 10 power units.");
        }
    }

    private void updatePowerLabel() {
        powerLabel.setText("Current power: " + power + " / " + POWER_TARGET);
        powerBar.setProgress((double) power / POWER_TARGET);
        powerBar.getStyleClass().remove("full");
        if (power == POWER_TARGET) {
            powerBar.getStyleClass().add("full");
        }
    }

    private void setPowerControlsDisabled(boolean disabled) {
        addTwoButton.setDisable(disabled);
        addThreeButton.setDisable(disabled);
        doubleButton.setDisable(disabled);
        resetPowerButton.setDisable(disabled);
    }

    private boolean alignModule(String module, String expectedModule, Label bay) {
        countInteraction();
        if (!module.equals(expectedModule)) {
            alignmentStatusLabel.setText(module + " rejected by " + bay.getText() + ". Re-read the ordering clue.");
            missionStatusLabel.setText("Signal mismatch. Try a different module and bay.");
            return false;
        }
        if (!alignedModules.add(module)) {
            return false;
        }

        Label source = switch (module) {
            case "ORION" -> orionModule;
            case "PULSE" -> pulseModule;
            case "NOVA" -> novaModule;
            default -> throw new IllegalArgumentException("Unknown signal module: " + module);
        };
        source.setDisable(true);
        bay.setText(bay.getText() + " — " + module + " connected");
        bay.setDisable(true);
        bay.getStyleClass().add("connected");

        if (alignedModules.size() == 3) {
            alignmentStatusLabel.setText("Signal alignment complete: 3 / 3 modules connected.");
            tick(alignmentStatusLabel);
            completeStep(4);
            onAlignmentComplete();
        } else {
            alignmentStatusLabel.setText("Signal modules connected: " + alignedModules.size() + " / 3.");
            tick(alignmentStatusLabel);
            missionStatusLabel.setText("Module accepted. Continue signal alignment.");
            tick(missionStatusLabel);
        }
        return true;
    }

    /**
     * Lights the step's pill in the tracker and points at the next one.
     */
    private void completeStep(int step) {
        Node done = stepTracker.getChildren().get(step - 1);
        done.getStyleClass().remove("active");
        done.getStyleClass().add("done");
        if (step < stepTracker.getChildren().size()) {
            stepTracker.getChildren().get(step).getStyleClass().add("active");
        }
    }

    /**
     * Adds a style class for a moment, such as a red flash on a rejected action.
     */
    private static void flash(Node node, String styleClass) {
        node.getStyleClass().add(styleClass);
        PauseTransition pause = new PauseTransition(Duration.millis(600));
        pause.setOnFinished(event -> node.getStyleClass().remove(styleClass));
        pause.play();
    }

    private void unlockAlignmentControls() {
        orionModule.setDisable(false);
        pulseModule.setDisable(false);
        novaModule.setDisable(false);
        forwardBay.setDisable(false);
        centerBay.setDisable(false);
        rearBay.setDisable(false);
    }
}
