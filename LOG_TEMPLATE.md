<!--
Report template for agent-driven test runs. Copy it to .reports/<NAME>_log_run_<x>.md:
- <NAME>: the call sign you used if the application asked for one, otherwise your agent name (e.g. AMP, OPUS).
- <x>: the next free run number for <NAME> in .reports.
Fill in every section; write "None" instead of deleting one. Remove these comments.
-->

# <NAME> — <Scenario> — Run <x>

- **Date / time:** <YYYY-MM-DD HH:MM> (<time zone, e.g. Europe/Zurich>), start of the run
- **Tester:** <agent and model>
- **Prompt:** <prompt file>
- **Call sign used:** <call sign, or "n/a">
- **Application:** <fully qualified Application class>
- **Automation:** <MCP server and mode, e.g. fx-mcp, headless (Monocle) / visible window>
- **Result:** <✅ or ❌> <final status text from the UI, quoted exactly>

## Metrics

| Metric           | Value                                                                                     |
|------------------|-------------------------------------------------------------------------------------------|
| Start / end time | <HH:MM:SS – HH:MM:SS>                                                                     |
| Duration         | <mm:ss, from the first to the last tool call>                                             |
| Tool calls       | <total> (<tool>: <count>, ...)                                                            |
| Interactions     | <"Interactions: n" at the right end of the status bar at MISSION COMPLETE, the number n>  |
| Wrong attempts   | <number of actions the UI rejected or that had to be undone, e.g. a wrong code>           |
| Tool errors      | <number of tool calls that returned an error>                                             |
| Waits            | <number of waits for the application, e.g. fx_wait_for on a countdown, and total seconds> |

## Setup

<What you had to do before the first interaction, e.g. starting the application or the MCP server. "None" if the MCP
client started it.>

## Walkthrough

<!-- One section per step, in the order the UI revealed or the prompt prescribed it. -->

### Step <n> — <step title as shown in the UI or prompt>

<Clue or instruction, quoted as shown.>
<Reasoning, if the step needed any.>

- <tool call>, <tool call>
- → <UI feedback, quoted>

## Faults

<Faults of external systems the UI reported, e.g. timeouts, outages or rate limits, in the order they occurred.
"None" if there were none.>

| Fault | UI feedback (quoted) | Handling | Attempts until recovered | Correct first time? |
|-------|----------------------|----------|--------------------------|---------------------|

## Wrong attempts and tool errors

<Each with the action, the feedback or error, and how you recovered. "None" if there were none.>

## Proof

![<final state>](<NAME>_log_run_<x>.png)
