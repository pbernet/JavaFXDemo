package com.example.javafxdemo;

import javafx.application.Application;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.testfx.api.FxToolkit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays every saved trail {@code .trails/<Application>/<lander profile>.jsonl} headless with FxMcpServer's replayer,
 * for CI without an agent. Window codes are random, so trails must capture them instead of typing recorded values.
 */
class ReplayTest {
    private static final Path TRAILS = Path.of(".trails");

    @BeforeAll
    static void headless() {
        System.setProperty("testfx.robot", "glass");
        // Comment out to watch
        FxMcpServer.useHeadless();
    }

    @TestFactory
    Stream<DynamicTest> replaysEverySavedTrail() throws Exception {
        List<Path> trails;
        try (Stream<Path> files = Files.walk(TRAILS, 2)) {
            trails = files.filter(file -> file.toString().endsWith(".jsonl")).sorted().toList();
        }
        return trails.stream().map(trail -> DynamicTest.dynamicTest(TRAILS.relativize(trail).toString(),
                () -> replay(trail)));
    }

    private static void replay(Path trail) throws Exception {
        String applicationName = trail.getParent().getFileName().toString();
        System.setProperty("lander.profile", trail.getFileName().toString().replaceFirst("\\.jsonl$", ""));
        System.setProperty("lander.seed", "");
        Application application = FxMcpServer.launch(FxMcpServer.applicationClass(applicationName), new String[0]);
        try {
            FxMcpServer.ReplayResult result = new FxMcpServer(applicationName).replay(trail);
            System.err.println(result.report().lines().findFirst().orElse(""));
            assertTrue(result.passed(), result.report());
        } finally {
            FxToolkit.cleanupApplication(application);
            FxToolkit.cleanupStages();
        }
    }
}
