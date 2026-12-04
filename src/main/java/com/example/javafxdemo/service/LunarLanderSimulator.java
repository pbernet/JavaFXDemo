package com.example.javafxdemo.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The "external" lunar lander system: a real HTTP server on localhost that injects faults on a fixed schedule, so
 * every run of a profile meets the same faults in the same order. Every fault can be recovered from the client.
 * The window codes are random, so every run needs other sync codes, unless it repeats a seed.
 * <pre>
 * GET  /lander/link            handshake
 * GET  /lander/telemetry       altitude, fuel, window code, timestamp
 * POST /lander/commands/{id}   sync the beacon; body = sync code (window code + 10); NOT idempotent
 * GET  /lander/commands/{id}   EXECUTED or UNKNOWN
 * </pre>
 */
public class LunarLanderSimulator {
    public static final String LANDER_ID = "EAGLE-7";
    private static final int HANDOVER_OFFSET = 10; // the beacon's target power
    private static final long SLOW_ANSWER_MILLIS = 5000; // longer than the client's 3 s timeout

    /**
     * Fault schedule: how often each fault occurs, in this order: busy, stale, slow, blackout, rate limit, lost.
     */
    public enum Profile {
        CALM(0, 0, 0, 0, 0, false),
        FLAKY(1, 1, 1, 15, 8, true),
        HOSTILE(2, 2, 2, 25, 12, true);

        private final int busyLinks;
        private final int staleTelemetry;
        private final int slowTelemetry;
        private final int blackoutSeconds;
        private final int retryAfterSeconds;
        private final boolean lostHandover;

        Profile(int busyLinks, int staleTelemetry, int slowTelemetry, int blackoutSeconds, int retryAfterSeconds,
                boolean lostHandover) {
            this.busyLinks = busyLinks;
            this.staleTelemetry = staleTelemetry;
            this.slowTelemetry = slowTelemetry;
            this.blackoutSeconds = blackoutSeconds;
            this.retryAfterSeconds = retryAfterSeconds;
            this.lostHandover = lostHandover;
        }
    }

    private record Response(int status, String body, Map<String, String> headers, long delayMillis) {
        Response(int status, String body) {
            this(status, body, Map.of(), 0);
        }
    }

    private interface Handler {
        Response handle(HttpExchange exchange) throws IOException;
    }

    private final Profile profile;
    // Random per run, like a booking number from a real backend: a window code for each epoch, and the stale one
    private final int[] windowCodes;
    private final int staleWindowCode;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "lunar-lander");
        thread.setDaemon(true);
        return thread;
    });
    private HttpServer server;
    private int port;

    private int linkRequests;
    private int telemetryRequests;
    private boolean blackoutDone;
    private boolean rateLimitPending;
    private long cooldownUntil;
    private boolean lostHandoverDone;
    private boolean handedOver;
    private int epoch;
    private final Set<String> executedCommands = new HashSet<>();

    /**
     * @param seed the same seed gives the same window codes, e.g. to repeat a run
     */
    public LunarLanderSimulator(Profile profile, long seed) {
        this.profile = profile;
        int[] codes = new Random(seed).ints(1000, 10000).distinct().limit(6).toArray();
        staleWindowCode = codes[0];
        windowCodes = Arrays.copyOfRange(codes, 1, codes.length);
    }

    public URI start() throws IOException {
        listen(0);
        return URI.create("http://127.0.0.1:" + port);
    }

    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void listen(int requestedPort) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), requestedPort), 0);
        server.createContext("/lander/link", exchange -> respond(exchange, ignored -> link()));
        server.createContext("/lander/telemetry", exchange -> respond(exchange, ignored -> telemetry()));
        server.createContext("/lander/commands/", exchange -> respond(exchange, this::command));
        server.setExecutor(executor);
        server.start();
        port = server.getAddress().getPort();
    }

    private void respond(HttpExchange exchange, Handler handler) {
        try (exchange) {
            Response response;
            synchronized (this) {
                response = handler.handle(exchange);
            }
            if (response.delayMillis() > 0) {
                Thread.sleep(response.delayMillis());
            }
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            response.headers().forEach(exchange.getResponseHeaders()::set);
            exchange.sendResponseHeaders(response.status(), body.length);
            exchange.getResponseBody().write(body);
        } catch (IOException | InterruptedException ignored) {
            // the client gave up, e.g. after its timeout
        }
    }

    private Response link() {
        linkRequests++;
        if (linkRequests <= profile.busyLinks) {
            return new Response(503, "{\"error\":\"LANDER_BUSY\"}");
        }
        long now = System.currentTimeMillis();
        if (rateLimitPending || now < cooldownUntil) {
            // asking again during the cooldown restarts it
            rateLimitPending = false;
            cooldownUntil = now + profile.retryAfterSeconds * 1000L;
            return new Response(429, "{\"error\":\"RATE_LIMITED\"}",
                    Map.of("Retry-After", Integer.toString(profile.retryAfterSeconds)), 0);
        }
        return new Response(200, "{\"lander\":\"" + LANDER_ID + "\"}");
    }

    private Response telemetry() {
        telemetryRequests++;
        long now = System.currentTimeMillis();
        if (telemetryRequests <= profile.staleTelemetry) {
            return telemetry(now - 40_000, 1350, 64, staleWindowCode, 0);
        }
        if (telemetryRequests <= profile.staleTelemetry + profile.slowTelemetry) {
            return telemetry(now, altitude(), fuel(), windowCodes[epoch], SLOW_ANSWER_MILLIS);
        }
        if (profile.blackoutSeconds > 0 && !blackoutDone) {
            blackoutDone = true;
            rateLimitPending = profile.retryAfterSeconds > 0; // everyone reconnects at once after the blackout
            Thread.ofVirtual().start(this::blackout);
            return new Response(503, "{\"error\":\"LOSS_OF_SIGNAL\"}",
                    Map.of("X-Next-Contact", Integer.toString(profile.blackoutSeconds)), 0);
        }
        return telemetry(now, altitude(), fuel(), windowCodes[epoch], 0);
    }

    private Response telemetry(long timestamp, int altitude, int fuel, int windowCode, long delayMillis) {
        return new Response(200, "{\"lander\":\"" + LANDER_ID + "\",\"altitude\":" + altitude + ",\"fuel\":" + fuel
                + ",\"windowCode\":" + windowCode + ",\"timestamp\":" + timestamp + "}", Map.of(), delayMillis);
    }

    private int altitude() {
        return 1200 - 80 * epoch;
    }

    private int fuel() {
        return 61 - 9 * epoch;
    }

    /**
     * The lander is behind the Moon: the port refuses connections until the next contact window.
     */
    private void blackout() {
        try {
            Thread.sleep(300); // let the LOSS_OF_SIGNAL answer reach the client first
            server.stop(0);
            Thread.sleep(profile.blackoutSeconds * 1000L - 500); // back just before the announced contact window
            listen(port);
        } catch (IOException | InterruptedException exception) {
            exception.printStackTrace();
        }
    }

    private Response command(HttpExchange exchange) throws IOException {
        String commandId = exchange.getRequestURI().getPath().substring("/lander/commands/".length());
        if (exchange.getRequestMethod().equals("GET")) {
            String status = executedCommands.contains(commandId) ? "EXECUTED" : "UNKNOWN";
            return new Response(200, "{\"command\":\"" + commandId + "\",\"status\":\"" + status + "\"}");
        }

        String code = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (!code.equals(Integer.toString(windowCodes[epoch] + HANDOVER_OFFSET))) {
            return new Response(409, "{\"error\":\"" + (isExpired(code) ? "CODE_EXPIRED" : "INVALID_CODE") + "\"}");
        }
        if (handedOver) {
            // a second burn pushes the lander out of its window: it needs a new window code
            handedOver = false;
            executedCommands.clear();
            epoch = Math.min(epoch + 1, windowCodes.length - 1);
            return new Response(409, "{\"error\":\"DUPLICATE_BURN\"}");
        }
        handedOver = true;
        executedCommands.add(commandId);
        String body = "{\"command\":\"" + commandId + "\",\"status\":\"EXECUTED\"}";
        if (profile.lostHandover && !lostHandoverDone) {
            lostHandoverDone = true;
            return new Response(200, body, Map.of(), SLOW_ANSWER_MILLIS); // executed, but the answer gets lost
        }
        return new Response(200, body);
    }

    private boolean isExpired(String code) {
        if (code.equals(Integer.toString(staleWindowCode + HANDOVER_OFFSET))) {
            return true;
        }
        for (int old = 0; old < epoch; old++) {
            if (code.equals(Integer.toString(windowCodes[old] + HANDOVER_OFFSET))) {
                return true;
            }
        }
        return false;
    }
}
