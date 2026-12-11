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
import java.util.Random;

/**
 * The beacon game. The lunar lander's fault schedule comes from {@code -Dlander.profile=calm|flaky|hostile}, its
 * window codes from {@code -Dlander.seed=<number>} (random when empty).
 */
public class BeaconGameApplication extends Application {
    private LunarLanderSimulator lander;

    @Override
    public void start(Stage stage) throws IOException {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("beacon-game.fxml"));
        Parent root = loader.load();

        String profile = System.getProperty("lander.profile", "flaky");
        Profile landerProfile = Profile.valueOf(profile.toUpperCase(Locale.ROOT));
        // the title shows the seed, so any run can be repeated with the same window codes
        String seedProperty = System.getProperty("lander.seed", "");
        long seed = seedProperty.isBlank() ? new Random().nextInt(1_000_000) : Long.parseLong(seedProperty.trim());
        lander = new LunarLanderSimulator(landerProfile, seed);
        BeaconGameController controller = loader.getController();
        controller.connectTo(lander.start());
        if (landerProfile == Profile.HOSTILE) {
            controller.garbleStatusLine();
        }

        stage.setTitle("BEACON LAUNCH MISSION - profile: " + profile + " - seed: " + seed);
        stage.setScene(new Scene(root, 1280, 780));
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
