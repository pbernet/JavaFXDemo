# JavaFXDemo

## Goal-driven local ad hoc testing

`BeaconGameApplication` is a small JavaFX game designed to demonstrate agent-driven local testing. The UI reveals a
mission and clues incrementally, while the tester (= the local coding agent) has only the goal of completing the
mission.

Use [`GOAL_DRIVEN_GAME_TEST_PROMPT.md`](GOAL_DRIVEN_GAME_TEST_PROMPT.md) as the tester prompt. The tester drives the
application through the `fx-mcp` MCP server (see below).

[`LOCAL_AD_HOC_TEST_PROMPT.md`](LOCAL_AD_HOC_TEST_PROMPT.md) is a prescribed workflow for `HttpStatusApplication`,
driven through the `fx-mcp-http` server. Both prompts write a report to `.reports` using
[`LOG_TEMPLATE.md`](LOG_TEMPLATE.md).

## fx-mcp: drive the JavaFX app from a coding agent

[`FxMcpServer`](src/main/java/com/example/javafxdemo/FxMcpServer.java) is to these JavaFX apps what Playwright MCP is to
a browser. It starts an unmodified application in its own JVM, serves MCP over stdio and performs the actions with
TestFX's `FxRobot`, i.e. with real mouse and keyboard events.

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

1. The agent starts the server from its MCP config (see the registration sections below) and calls its tools.
2. `FxMcpServer` launches the target app in the same JVM. Clicks, typing and drags go through `FxRobot`; snapshots
   and screenshots read the scene graph on the JavaFX thread.
3. The app renders either on Monocle (headless) or in a real window.

| Tool                     | Does                                                                                                |
|--------------------------|-----------------------------------------------------------------------------------------------------|
| `fx_snapshot`            | Controls (by `fx:id`) with type, text and state, plus open windows and their buttons                |
| `fx_wait_for`            | Wait up to 30 s until a text appears in a control, window title or dialog, then return the snapshot |
| `fx_screenshot`          | PNG of the most recently opened window, e.g. an open dialog                                         |
| `fx_click`               | Click a control                                                                                     |
| `fx_set_text`            | Replace the text of a text field by typing                                                          |
| `fx_drag`                | Drag a control and drop it on another                                                               |
| `fx_click_dialog_button` | Click a dialog button by `ButtonBar.ButtonData`, e.g. `OK_DONE`, `CANCEL_CLOSE`                     |
| `fx_close`               | Close the application                                                                               |

The MCP client starts the server, which compiles the project and launches the app. Defaults come from the
`pom.xml` properties `app` (`BeaconGameApplication`) and `headless`; override them with `-Dapp=...` or
`-Dheadless=...` in the command. `-Dapp` takes any of the `Application` classes, e.g. `HttpStatusApplication`.

MCP clients such as Amp and Claude Code start every registered MCP server when they start. FxMcpServer therefore
launches its application only on the first tool call, so a window opens only for the application a prompt actually
uses. `fx_close` closes the application and stops its server; restart the server before the next run (`/mcp` →
reconnect in Claude Code, reload the MCP servers in Amp).

### Register in Claude Code

This repository already contains the registrations in [`.mcp.json`](.mcp.json) (project scope, shared via git):
`fx-mcp` for `BeaconGameApplication` and `fx-mcp-http` for `HttpStatusApplication`. To create them yourself, run from
the project root:

```bash
claude mcp add -s project fx-mcp -- ./mvnw -q compile exec:exec@fx-mcp
claude mcp add -s project fx-mcp-http -- ./mvnw -q compile exec:exec@fx-mcp -Dapp=HttpStatusApplication
# headless (Monocle) instead of a visible window: append -Dheadless=true
```

On Windows replace `./mvnw` with `mvnw.cmd`. Claude Code starts project servers in the project root.

1. Start `claude` in the project root. It asks once to approve the project's MCP servers: approve `fx-mcp` and
   `fx-mcp-http`.
2. Check them with `claude mcp list` (`fx-mcp: ... ✔ Connected`) or `/mcp` inside Claude Code.
3. Run a tester prompt, e.g. `run GOAL_DRIVEN_GAME_TEST_PROMPT.md`.

Remove one with `claude mcp remove fx-mcp -s project`. Use `-s user` instead of `-s project` to register it for all
your projects; the command then needs the absolute project path (see Amp below).

### Register in Amp and other MCP clients

Add the server to `amp.mcpServers` in `~/.config/amp/settings.json` (or the client's MCP config). The Maven wrapper
must run in the project root, so change there first:

```json
"fx-mcp": {
  "command": "sh",
  "args": ["-c", "cd /path/to/JavaFXDemo && exec ./mvnw -q compile exec:exec@fx-mcp"]
}
```

Add `fx-mcp-http` the same way, with `-Dapp=HttpStatusApplication` appended to the command.

### Headless (Monocle) or visible window

- `-Dheadless=true`: runs on [Monocle](https://github.com/TestFX/Monocle), a JavaFX platform without a screen. No
  window opens, FxRobot's input stays inside the JVM, so it works on CI servers without a display and does not touch
  your mouse. Screenshots still work.
- `-Dheadless=false` (default): opens the real window and you watch FxRobot move the real mouse. The OS must allow
  synthetic input: on macOS grant **Accessibility** permission to the app that starts the agent (e.g. iTerm, Terminal,
  IntelliJ) in System Settings → Privacy & Security; on Linux use an X11 session (Wayland blocks synthetic input).
  Windows needs nothing.

Headless support per JavaFX version:

| JavaFX           | Headless option                                        | Status                                                                                                                                 |
|------------------|--------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| 23 (used here)   | Monocle 21.0.2                                         | Works                                                                                                                                  |
| 25 LTS (JDK 23+) | Monocle 21.0.2                                         | Works, tested with 25.0.5.1 on JDK 24 (`-Djavafx.version=25.0.5.1`). JavaFX 25 has no built-in headless platform, not even in 25.0.5.1 |
| 26+ (JDK 24+)    | Built-in `-Dglass.platform=Headless`, replaces Monocle | Not used by `FxMcpServer` yet                                                                                                          |

Monocle's last release is 21.0.2 (2024) and it uses JavaFX internals, so re-test it after each JavaFX upgrade. Gluon
announced a backport of the built-in headless platform to the LTS releases; once a JavaFX 25 update contains it,
switch to it there as well.
