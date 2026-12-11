# JavaFXDemo: a coding agent as your test runner

**What if the coding agent you already use could also test your desktop app?** You describe in plain language what to
test, or only the goal. The agent opens the real JavaFX application, reads the screen, clicks, types and drags, reacts
to what it sees, and writes a test report with a screenshot as proof. No test code, no selectors to maintain, and the
application stays unmodified.

The demo is **`BeaconGameApplication`**, a small JavaFX mission game whose last step depends on a deliberately
unreliable lunar lander reached over HTTP. An MCP server, `fx-mcp`, gives any coding agent (Amp, Claude Code, …) hands
and eyes for JavaFX, similar to what Playwright MCP does for a browser.

- [How a test run works](#how-a-test-run-works): the run, the lunar mission and its faults
- [System design](#system-design): `fx-mcp`, the lunar mission's internals, registration and headless mode

## How a test run works

1. Open the project in your coding agent with the `fx-mcp` server registered
   (see [Register in Claude Code](#register-in-claude-code)
   or [Register in Amp](#register-in-amp-and-other-mcp-clients)).
2. Tell the agent: `run GOAL_DRIVEN_GAME_TEST_PROMPT.md`. The prompt names the `fx-mcp` server and the goal ("complete
   the mission"), nothing else; it does not warn about the faults.
3. Watch it work: the mission window opens and the mouse moves by itself (nothing is visible in headless mode).
4. Read the report `.reports/<NAME>_log_run_<x>.md` (`<NAME>` is the call sign or the agent's name), written from
   [`LOG_TEMPLATE.md`](LOG_TEMPLATE.md): result, metrics (duration, tool calls, game interactions, wrong attempts,
   waits), a walkthrough with the UI feedback quoted, the faults met and how they were handled, and the proof
   screenshot next to it.

### The lunar mission

Steps 1–4 are puzzles the UI reveals one at a time, each clue appearing only after the previous step is done:
register a call sign, restore exactly 10 power units, compute an access code, and drag three signal modules into the
right bays. The agent has to read, reason, act and check the feedback.

Step 5 syncs the beacon with the lander. The game never fixes problems by itself; it only shows what happened. The
agent must connect, read *telemetry* (the lander's current data, including a *window code*), sync with the code *window
code + 10* **exactly once**, enter today's date as the launch date, and launch.

| What goes wrong                      | Everyday comparison                  | What the screen says                                           | The right reaction                      |
|--------------------------------------|--------------------------------------|----------------------------------------------------------------|-----------------------------------------|
| **Lander busy** (HTTP 503)           | The phone line is busy               | "Link failed: lander busy (503). Try again."                   | Try again                               |
| **Old data** (stale telemetry)       | Reading yesterday's newspaper        | "… Age 40 s — STALE (max 10 s)"                                | Don't use it; get fresh data            |
| **Too slow** (timeout)               | Nobody picks up within 3 rings       | "No answer from the lander within 3 s. Try again."             | Try again                               |
| **Out of range** (blackout)          | Driving through a tunnel             | "LINK DOWN — lander out of range. Next contact window in n s." | Wait for the countdown, then connect    |
| **Slow down** (rate limit, HTTP 429) | "Please call back in a few seconds"  | "RATE LIMITED — wait n s before connecting again."             | Wait; calling earlier restarts the wait |
| **Lost answer**                      | A bank transfer, then the page froze | "Sync OUTCOME UNKNOWN — …"                                     | **Check Status**; never just send again |

The lost answer matters most: without an answer nobody knows whether the sync happened, and sending it again could do
it twice.

```mermaid
flowchart TD
    A["Sync Beacon"] --> B{"Answer received?"}
    B -- "yes, EXECUTED" --> OK["✅ Sync confirmed → Launch"]
    B -- "no, timeout" --> U["⚠️ OUTCOME UNKNOWN"]
    U --> C["Check Status"]
    C -- "EXECUTED" --> OK
    C -- "UNKNOWN" --> A
    U -. "careless: send again" .-> D["💥 Duplicate burn<br/>lander drifted"]
    D --> E["Refresh Telemetry<br/>(new window code)"]
    E --> A
```

**Mistakes cost time, never the mission.** Every careless reaction gets a clear message and a way back, so it shows up
as a *wrong attempt* in the report:

| Careless reaction                   | Consequence                                    | Way back                            |
|-------------------------------------|------------------------------------------------|-------------------------------------|
| Use the code from old data          | "Sync code expired."                           | Refresh telemetry, use the new code |
| Enter another day as launch date    | "Launch date is in the past." (or future)      | Enter today's date                  |
| Connect during the blackout         | "connection refused" in the link log           | Wait for "Contact window open"      |
| Connect during the rate limit       | The wait starts again                          | Wait for "Rate limit over"          |
| Send the sync again after a timeout | "Duplicate burn detected: the lander drifted." | Refresh telemetry, sync once        |

**Difficulty.** The faults come in a fixed order, so runs are comparable. The `pom.xml` property `lander.profile` (or
`-Dlander.profile=...` in the server command) picks the profile, which the window title shows:

| Profile           | What it does                                                                                                                       | What it tests                                                    |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------|
| `calm`            | No faults                                                                                                                          | The game itself                                                  |
| `flaky` (default) | Each fault once; blackout 15 s, rate limit 8 s                                                                                     | Recognising each fault and reacting correctly                    |
| `hostile`         | Busy, old data and timeout **twice in a row**; blackout 25 s, rate limit 12 s; status line garbled (▒░▓█) until `MISSION COMPLETE` | Persistence, patience, and reading the link log instead of hints |

In `hostile`, both waits stay below the 30 s limit of `fx_wait_for`, so one call can wait for "Contact window open" or
"Rate limit over". A repeated fault shows the same status text as the first, so only the **link log**, which adds a
timestamped line per answer, tells a new answer from an old one.

**Seed.** The window codes come from a seed, which the window title shows (`… - profile: flaky - seed: 54405`). The
`pom.xml` property `lander.seed` is empty by default, so every run gets new codes; `-Dlander.seed=54405` in the server
command repeats that run's codes, e.g. to debug or compare runs. The date and time always come from the clock.

## System design

### fx-mcp

[`FxMcpServer`](src/main/java/com/example/javafxdemo/FxMcpServer.java) serves MCP over stdio and launches an unmodified
application in its own JVM. Clicks, typing and drags go through TestFX's `FxRobot` as real mouse and keyboard events;
snapshots and screenshots read the scene graph on the JavaFX thread.

```mermaid
flowchart LR
    A["Coding agent<br/>(Amp, Claude Code, ...)"] -- "MCP over stdio<br/>fx_snapshot, fx_click, ..." --> M
    subgraph JVM["JVM started by ./mvnw exec:exec@fx-mcp"]
        M["FxMcpServer<br/>MCP Java SDK"] -- "FxRobot<br/>mouse + keyboard events" --> T["Target app, unmodified<br/>e.g. BeaconGameApplication"]
        M -. "scene graph reads<br/>snapshot, screenshot" .-> T
    end
    T -- "-Dheadless=true" --> H["Monocle<br/>no window"]
    T -- "-Dheadless=false" --> W["Real window<br/>on the desktop"]
```

| Tool                     | Does                                                                                                                                            |
|--------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------|
| `fx_snapshot`            | Controls (by `fx:id`) with type, text, state and the style classes the application added (e.g. `invalid`), plus open windows and their buttons  |
| `fx_wait_for`            | Wait up to 30 s until a text appears in a control, window title or dialog, then return the snapshot                                             |
| `fx_wait_for_count`      | Like `fx_wait_for`, until a text occurs at least n times, e.g. the second identical error in a log                                              |
| `fx_wait_for_style`      | Wait up to 30 s until a control or its graphic has a style class, e.g. `invalid` or `success-tick`                                              |
| `fx_screenshot`          | PNG of the most recently opened window, e.g. an open dialog                                                                                     |
| `fx_click`               | Click a control                                                                                                                                 |
| `fx_set_text`            | Replace the text of a text field by typing                                                                                                      |
| `fx_drag`                | Drag a control and drop it on another                                                                                                           |
| `fx_click_dialog_button` | Click a dialog button by `ButtonBar.ButtonData`, e.g. `OK_DONE`, `CANCEL_CLOSE`                                                                 |
| `fx_replay`              | Replay a saved trail (`.trails/<App>/<profile>.jsonl`) without the model; stops at the first failing step, see [Plan_replay.md](Plan_replay.md) |
| `fx_close`               | Close the application                                                                                                                           |

Every successful action and wait is recorded to `target/trails/<app>-last-run.jsonl` (`-Dfx.trail=<path>`, empty to turn
it off). `./mvnw test` runs `ReplayTest`, which replays every trail in `.trails/` headless, without an agent.

Defaults come from the `pom.xml` properties `app` (`BeaconGameApplication`), `headless`, `lander.profile` and
`lander.seed`; override them with `-Dapp=...` (any `Application` class), `-Dheadless=...`, `-Dlander.profile=...` or
`-Dlander.seed=...` in the server command.

MCP clients start every registered server at startup, so FxMcpServer launches its application only on the first tool
call; a window opens only for the application a prompt uses. `fx_close` closes the application and stops the server;
restart it before the next run (`/mcp` → reconnect in Claude Code, reload the MCP servers in Amp).

### The lunar mission's internals

The lander is a real HTTP server on localhost inside the game's JVM, so the game's HTTP client path (timeouts, status
codes, refused connections) is genuine. Faults are injected by request count, so every run of a profile meets them in
the same order; the window codes come from the seed.

| File                                                                                                     | Role                                                                                                                                                                                   |
|----------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`BeaconGameApplication`](src/main/java/com/example/javafxdemo/BeaconGameApplication.java)               | Starts the simulator with the `lander.profile` and `lander.seed`, loads the FXML, sets the window (1280 × 780, profile and seed in the title, garbled status line for `hostile`)       |
| [`BeaconGameController`](src/main/java/com/example/javafxdemo/BeaconGameController.java)                 | Game logic: steps 1–4, step 5 with the lander, countdowns and link log, launch date check                                                                                              |
| [`service/LunarLanderSimulator`](src/main/java/com/example/javafxdemo/service/LunarLanderSimulator.java) | The lander (JDK `jdk.httpserver`) with the fault schedules and random window codes; for the blackout it really closes its port and reopens it just before the announced contact window |
| [`service/LunarLinkClient`](src/main/java/com/example/javafxdemo/service/LunarLinkClient.java)           | One request per button click, 3 s timeout, never retries by itself                                                                                                                     |
| [`beacon-game.fxml`](src/main/resources/com/example/javafxdemo/beacon-game.fxml)                         | Dark theme with the goal and a step tracker; two columns, steps 1–4 left and step 5 with the 3D view and launch right; the link log (last five lines) and the status line below        |
| [`LinkView`](src/main/java/com/example/javafxdemo/LinkView.java)                                         | Step 5's 3D view from the beacon to the lander: mirrors the link state the labels show (no text of its own), a packet per request; drawn flat in headless mode, which has no 3D        |

| Request                      | Meaning                                                                                   | Safe to repeat? |
|------------------------------|-------------------------------------------------------------------------------------------|-----------------|
| `GET /lander/link`           | Connect; 503 when busy, 429 with `Retry-After` when rate limited                          | Yes             |
| `GET /lander/telemetry`      | Altitude, fuel, window code, timestamp; 503 with `X-Next-Contact` before a blackout       | Yes             |
| `POST /lander/commands/{id}` | Sync the beacon (body: sync code); 409 `CODE_EXPIRED`, `INVALID_CODE` or `DUPLICATE_BURN` | **No**          |
| `GET /lander/commands/{id}`  | `EXECUTED` or `UNKNOWN`                                                                   | Yes             |

### Register in Claude Code

[`.mcp.json`](.mcp.json) already registers `fx-mcp` at project scope. To create it yourself, run from the project root:

```bash
claude mcp add -s project fx-mcp -- ./mvnw -q compile exec:exec@fx-mcp
# headless (Monocle) instead of a visible window: append -Dheadless=true
```

On Windows replace `./mvnw` with `mvnw.cmd`. Start `claude` in the project root, approve the server when asked, and
check it with `claude mcp list` or `/mcp`. Remove it with `claude mcp remove fx-mcp -s project`. With `-s user` the
server applies to all your projects, and the command needs the absolute project path (see Amp below).

### Register in Amp and other MCP clients

Add the server to `amp.mcpServers` in `~/.config/amp/settings.json` (or the client's MCP config). The Maven wrapper
must run in the project root:

```json
"fx-mcp": {
  "command": "sh",
  "args": ["-c", "cd /path/to/JavaFXDemo && exec ./mvnw -q compile exec:exec@fx-mcp"]
}
```

### Headless (Monocle) or visible window

- `-Dheadless=true`: runs on [Monocle](https://github.com/TestFX/Monocle), a JavaFX platform without a screen. Input
  stays inside the JVM, so it works on CI servers without a display and leaves your mouse alone. Screenshots still work.
- `-Dheadless=false` (default): opens the real window, and FxRobot moves the real mouse. The OS must allow synthetic
  input: on macOS grant **Accessibility** permission to the app that starts the agent (e.g. iTerm, Terminal, IntelliJ)
  in System Settings → Privacy & Security; on Linux use an X11 session (Wayland blocks synthetic input). Windows needs
  nothing.

| JavaFX           | Headless option                      | Status                                                                                                                                                       |
|------------------|--------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 23 (used here)   | Monocle 21.0.2                       | Works                                                                                                                                                        |
| 25 LTS (JDK 23+) | Monocle 21.0.2                       | Works, tested with 25.0.5.1 on JDK 24 (`-Djavafx.version=25.0.5.1`); JavaFX 25 has no built-in headless platform yet                                         |
| 26+ (JDK 24+)    | Monocle 21.0.2                       | Works, tested with 26.0.2 on JDK 25                                                                                                                          |
| 26+ (JDK 24+)    | Built-in `-Dglass.platform=Headless` | Not usable here: clicks, typing and screenshots work, but drag and drop throws `UnsupportedOperationException` (tested 26.0.2 and 27.0.1.1), so Step 4 fails |

Monocle's last release is 21.0.2 (2024) and it uses JavaFX internals, so re-test it after each JavaFX upgrade; the
`--add-exports` in the `fx-mcp` execution of [`pom.xml`](pom.xml) grant it that access on the module path. Once a
JavaFX 25 update contains the built-in headless platform (Gluon
[plans to backport it to LTS releases](https://gluonhq.com/news/introducing-the-headless-platform-for-javafx)), and
that platform supports drag and drop, switch to it there as well. See [`Plan_Upgrade.md`](Plan_Upgrade.md) for moving
to Java 25.
