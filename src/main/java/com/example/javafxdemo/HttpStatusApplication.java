package com.example.javafxdemo;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

public class HttpStatusApplication extends Application {
    // Instrumentation for local ad hoc testing
    private FxAutomationBridge automationBridge;

    @Override
    public void start(Stage stage) throws Exception {
        FXMLLoader loader = new FXMLLoader(getClass().getResource("http-status.fxml"));
        Parent root = loader.load();

        Scene scene = new Scene(root, 400, 400);
        stage.setTitle("HTTP status with retry");
        stage.setScene(scene);
        stage.show();

        if (getParameters().getUnnamed().contains("--automation")) {
            automationBridge = FxAutomationBridge.start(loader.getNamespace());
            System.out.println("AUTOMATION_URL=" + automationBridge.baseUrl());
        }
    }

    @Override
    public void stop() {
        if (automationBridge != null) {
            automationBridge.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
