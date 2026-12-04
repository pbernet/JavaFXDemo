package com.example.javafxdemo;

import com.example.javafxdemo.service.LunarLinkClient;
import com.example.javafxdemo.service.LunarLinkClient.Reply;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.util.Duration;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.LocalTime;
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

    @FXML
    private TextField callSignField;
    @FXML
    private Button registerButton;
    @FXML
    private Label powerLabel;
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

    void connectTo(URI landerUri) {
        lander = new LunarLinkClient(landerUri);
    }

    /**
     * Hostile profile: the status line shows only noise, so the link log is the only reliable feedback.
     */
    void garbleStatusLine() {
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
        linkClueLabel.setText("Sync beacon with lunar lander before launch: establish a link, read fresh "
                + "telemetry (at most " + MAX_TELEMETRY_AGE_SECONDS + " s old) and sync the beacon exactly once. "
                + "Sync code = window code + target power.");
        linkStatusLabel.setText("Link not established.");
        connectButton.setDisable(false);
        missionStatusLabel.setText("Signal aligned. Link the beacon to the lunar lander.");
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
                refreshTelemetryButton.setDisable(false);
                checkStatusButton.setDisable(unknownCommand == null);
                missionStatusLabel.setText("Link established. Read fresh telemetry.");
                return;
            }
            connectButton.setDisable(false);
            if (reply.status() == 429) {
                startCountdown(reply.header("Retry-After", 5),
                        seconds -> "RATE LIMITED — wait " + seconds + " s before connecting again.",
                        "Rate limit over. Connect again.");
                missionStatusLabel.setText("The lander is limiting connection attempts.");
            } else if (reply.status() == 503) {
                linkStatusLabel.setText("Link failed: lander busy (503). Try again.");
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
                missionStatusLabel.setText("Loss of signal. Re-establish the link when the lander is back in range.");
                return;
            }
            if (reply.status() != 200) {
                missionStatusLabel.setText("Telemetry failed: unexpected answer " + reply.status() + ".");
                return;
            }
            long age = Math.max(0, (System.currentTimeMillis() - Long.parseLong(reply.field("timestamp"))) / 1000);
            boolean stale = age > MAX_TELEMETRY_AGE_SECONDS;
            telemetryLabel.setText("Altitude " + reply.field("altitude") + " m · Fuel " + reply.field("fuel")
                    + " % · Window code " + reply.field("windowCode") + " · Age " + age + " s"
                    + (stale ? " — STALE (max " + MAX_TELEMETRY_AGE_SECONDS + " s)" : ""));
            dockingCodeField.setDisable(false);
            handoverButton.setDisable(false);
            missionStatusLabel.setText(stale ? "Telemetry is stale. Do not rely on its values."
                    : "Fresh telemetry received. Sync the beacon with the lander.");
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
                        case "CODE_EXPIRED" -> missionStatusLabel.setText(
                                "Sync code expired. Use the window code from fresh telemetry.");
                        case "DUPLICATE_BURN" -> {
                            unknownCommand = null;
                            checkStatusButton.setDisable(true);
                            dockingCodeField.setDisable(true);
                            handoverButton.setDisable(true);
                            telemetryLabel.setText("Telemetry outdated: the lander drifted.");
                            missionStatusLabel.setText("Duplicate burn detected: the lander drifted. Re-sync "
                                    + "required — read fresh telemetry and sync the beacon again.");
                        }
                        default -> missionStatusLabel.setText("Invalid sync code. Re-read the clue.");
                    }
                }, error -> {
                    handoverButton.setDisable(false);
                    if (error instanceof HttpTimeoutException) {
                        unknownCommand = commandId;
                        checkStatusButton.setDisable(false);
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
        launchButton.setDisable(false);
        missionStatusLabel.setText("Beacon synced with lander " + landerId + ". The beacon is ready to launch.");
    }

    private void linkProblem(Throwable error) {
        if (error instanceof ConnectException) {
            linkDown();
            if (countdown == null) {
                linkStatusLabel.setText("LINK DOWN — connection refused. Try connecting again.");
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
        call.whenComplete((reply, error) -> Platform.runLater(() -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error;
                log(description + " → " + describe(cause));
                onError.accept(cause);
            } else {
                log(description + " → " + reply.status() + " " + reply.body());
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

    private void log(String line) {
        linkLog.appendText(LocalTime.now().truncatedTo(ChronoUnit.SECONDS) + "  " + line + "\n");
    }

    @FXML
    private void initialize() {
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
            return;
        }

        callSign = enteredCallSign;
        callSignField.setDisable(true);
        registerButton.setDisable(true);
        setPowerControlsDisabled(false);
        missionStatusLabel.setText("Operator registered. Restore the beacon to exactly 10 power units.");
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
            alignmentClueLabel.setText("Route the lowest frequency forward, the middle frequency to center, "
                    + "and the highest frequency to the rear.");
            alignmentStatusLabel.setText("Drag each signal module to the correct bay.");
            missionStatusLabel.setText("Access granted. Align all three signal modules.");
        } else {
            missionStatusLabel.setText("Access denied. Re-read the clue and try again.");
        }
    }

    @FXML
    private void launchBeacon() {
        countInteraction();
        launchButton.setDisable(true);
        missionStatusLabel.setText("MISSION COMPLETE — Beacon launched by " + callSign + ", synced with lander " + landerId);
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
            return;
        }

        power = newPower;
        updatePowerLabel();
        if (power == POWER_TARGET) {
            setPowerControlsDisabled(true);
            codeClueLabel.setText("Access code = (target power × 4) + number of characters in your call sign.");
            accessCodeField.setDisable(false);
            verifyCodeButton.setDisable(false);
            missionStatusLabel.setText("Power restored. Calculate and verify the access code.");
        } else {
            missionStatusLabel.setText("Power changed. Reach exactly 10 power units.");
        }
    }

    private void updatePowerLabel() {
        powerLabel.setText("Current power: " + power + " / " + POWER_TARGET);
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

        if (alignedModules.size() == 3) {
            alignmentStatusLabel.setText("Signal alignment complete: 3 / 3 modules connected.");
            onAlignmentComplete();
        } else {
            alignmentStatusLabel.setText("Signal modules connected: " + alignedModules.size() + " / 3.");
            missionStatusLabel.setText("Module accepted. Continue signal alignment.");
        }
        return true;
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
