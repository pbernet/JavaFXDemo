package com.example.javafxdemo;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.io.IOException;

public class BeaconGameApplication extends Application {
    @Override
    public void start(Stage stage) throws IOException {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("beacon-game.fxml"));
        Parent root = loader.load();

        stage.setTitle("BEACON LAUNCH MISSION");
        stage.setScene(new Scene(root, 640, 700));
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
