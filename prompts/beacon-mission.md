# Complete the beacon launch mission

Use the `fx-mcp` MCP server tools for all interaction with the JavaFX application; it runs `BeaconGameApplication`.

Your goal is to complete the mission shown in the application. Use the information and feedback in the UI to determine
what to do. Stop only when the application reports `MISSION COMPLETE`, take the proof screenshot with `fx_screenshot`,
then close the application with `fx_close`.

## Saved runs (trails)

- If the trail named in the `fx_replay` tool description (`.trails/BeaconGameApplication/<profile>.jsonl`) exists,
  call `fx_replay` with it first. On `PASSED` continue with the proof screenshot. If it `STOPPED`, continue live from
  the failing step and state in the report that the replay stopped there and why.
- After a live success, save the minimal trail to that path, built from the raw log that `fx-mcp` records of this run
  (path in the server instructions, `target/trails/BeaconGameApplication-last-run.jsonl`): drop detours such as wrong or
  duplicate actions,
  keep the `fx_wait_for` steps, add waits where you only waited by thinking or by polling `fx_snapshot` (for a
  message that repeats, `fx_wait_for_count`), and replace every typed value that came
  from the screen or the clock by a `capture` step and a placeholder, e.g.
  `{"tool":"capture","args":{"id":"telemetryLabel","regex":"Window code (\\d+)","as":"windowCode"}}`, then
  `"${windowCode+10}"` or `"${today:dd.MM.yyyy}"`. Waits never contain changing values such as times.

As a last step write a report to folder .reports using the template [LOG_TEMPLATE.md](../LOG_TEMPLATE.md).
Add the GUI snapshot of the proof that you have completed the mission
