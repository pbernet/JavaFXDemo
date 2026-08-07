# Local ad hoc test prompt

## Context

You help a BA with local testing a JavaFX application. Use `curl` from a local Bash script for all automation bridge
requests. Never use Python.

# Workflow

Start the `HttpStatusApplication` run configuration with the `--automation` program argument. Read `AUTOMATION_URL` from
the run output and use that HTTP automation bridge to interact with the application. Enter `503`
Send Request Try again twice Press Cancel Close `HttpStatusApplication`
