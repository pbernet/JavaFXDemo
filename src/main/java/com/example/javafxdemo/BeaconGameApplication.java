package com.example.javafxdemo;

import com.example.javafxdemo.service.LunarLanderSimulator;
import com.example.javafxdemo.service.LunarLanderSimulator.Profile;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.io.IOException;
import java.util.Locale;

/**
 * The beacon game. The lunar lander's fault schedule comes from {@code -Dlander.profile=calm|flaky|hostile}.
 */
public class BeaconGameApplication extends Application {
    private LunarLanderSimulator lander;

    @Override
    public void start(Stage stage) throws IOException {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("beacon-game.fxml"));
        Parent root = loader.load();

        String profile = System.getProperty("lander.profile", "flaky");
        Profile landerProfile = Profile.valueOf(profile.toUpperCase(Locale.ROOT));
        lander = new LunarLanderSimulator(landerProfile);
        BeaconGameController controller = loader.getController();
        controller.connectTo(lander.start());
        if (landerProfile == Profile.HOSTILE) {
            controller.garbleStatusLine();
        }

        stage.setTitle("BEACON LAUNCH MISSION - profile: " + profile);
        stage.setScene(new Scene(root, 1280, 720));
        stage.show();
    }

    @Override
    public void stop() {
        lander.stop();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
