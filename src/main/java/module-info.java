module com.example.javafxdemo {
    requires javafx.controls;
    requires javafx.fxml;
    requires java.net.http;
    requires jdk.httpserver;


    opens com.example.javafxdemo to javafx.fxml;
    exports com.example.javafxdemo;
    exports com.example.javafxdemo.service;
    opens com.example.javafxdemo.service to javafx.fxml;
}
