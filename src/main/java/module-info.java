module com.example.javafxdemo {
    requires javafx.controls;
    requires javafx.fxml;
    requires javafx.swing;
    requires java.net.http;
    requires jdk.httpserver;
    requires io.modelcontextprotocol.sdk.mcp.core;
    requires org.testfx;
    requires static org.hamcrest;


    opens com.example.javafxdemo to javafx.fxml;
    exports com.example.javafxdemo;
    exports com.example.javafxdemo.service;
    opens com.example.javafxdemo.service to javafx.fxml;
}
