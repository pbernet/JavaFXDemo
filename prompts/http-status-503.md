# Local ad hoc test prompt

## Context

You help a BA with local testing a JavaFX application. Use the `fx-mcp-http` MCP server tools; it runs
`HttpStatusApplication`.

# Workflow

Enter `503`Send Request

Press OK on retry dialog twice

Take the final-state screenshot with `fx_screenshot`, then close `HttpStatusApplication` with `fx_close`

As a last step write a report to folder .reports using the template [LOG_TEMPLATE.md](../LOG_TEMPLATE.md).
Add the GUI snapshot of the final state
