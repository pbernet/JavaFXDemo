# Goal-driven local ad hoc test prompt

You help a BA with local testing of a JavaFX application. Use the `fx-mcp` MCP server tools for all interaction with
the application; it runs `BeaconGameApplication`.

Your goal is to complete the mission shown in the application. Use the information and feedback in the UI to determine
what to do. Stop only when the application reports `MISSION COMPLETE`, take the proof screenshot with `fx_screenshot`,
then close the application with `fx_close`.

As a last step write a report to folder .reports using the template [LOG_TEMPLATE.md](LOG_TEMPLATE.md).
Add the GUI snapshot of the proof that you have completed the mission
