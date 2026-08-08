package com.example.javafxdemo;

import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;

import java.util.HashSet;
import java.util.Set;

public class BeaconGameController {
    private static final int POWER_TARGET = 10;

    @FXML
    private TextField callSignField;
    @FXML
    private Button registerButton;
    @FXML
    private Label powerLabel;
    @FXML
    private Label missionStatusLabel;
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

    private String callSign;
    private int power;
    private final Set<String> alignedModules = new HashSet<>();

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
        changePower(power + 2);
    }

    @FXML
    private void addThreePower() {
        changePower(power + 3);
    }

    @FXML
    private void doublePower() {
        changePower(power * 2);
    }

    @FXML
    private void resetPower() {
        power = 0;
        updatePowerLabel();
        missionStatusLabel.setText("Power reset. Restore the beacon to exactly 10 power units.");
    }

    @FXML
    private void verifyCode() {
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
        launchButton.setDisable(true);
        missionStatusLabel.setText("MISSION COMPLETE — Beacon launched by " + callSign);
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
            launchButton.setDisable(false);
            missionStatusLabel.setText("Signal aligned. The beacon is ready to launch.");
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
