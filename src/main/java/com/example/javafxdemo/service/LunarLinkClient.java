package com.example.javafxdemo.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One HTTP request per call, 3 s timeout, no automatic retry: handling faults is up to the operator.
 */
public class LunarLinkClient {
    public static final Duration TIMEOUT = Duration.ofSeconds(3);

    public record Reply(int status, String body, HttpHeaders headers) {
        public String field(String name) {
            Matcher matcher = Pattern.compile("\"" + name + "\":\"?([^\",}]*)").matcher(body);
            return matcher.find() ? matcher.group(1) : "";
        }

        public int header(String name, int fallback) {
            return headers.firstValue(name).map(Integer::parseInt).orElse(fallback);
        }
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI base;

    public LunarLinkClient(URI base) {
        this.base = base;
    }

    public CompletableFuture<Reply> get(String path) {
        return send(request(path).GET());
    }

    public CompletableFuture<Reply> post(String path, String body) {
        return send(request(path).POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(base.resolve(path)).timeout(TIMEOUT);
    }

    private CompletableFuture<Reply> send(HttpRequest.Builder request) {
        return client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> new Reply(response.statusCode(), response.body(), response.headers()));
    }
}
