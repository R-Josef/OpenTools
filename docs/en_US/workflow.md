# Workflows

Run a dependency-ordered workflow from the CLI or MCP. Every step is a normal OpenTools task, so validation, workspace policy, jobs, logs, and result manifests still apply. Output artifacts of a successful step can be passed to later steps.

## Workflow file

```json
{
  "name": "fasta-summary-and-preview",
  "continueOnError": false,
  "steps": [
    {
      "id": "stats",
      "toolId": "fasta.stats",
      "parameters": {"input": "data/sample.fa"}
    },
    {
      "id": "preview",
      "toolId": "table.preview",
      "parameters": {"input": {"$output": "stats.out"}}
    }
  ]
}
```

- `id` is required and unique within one workflow.
- `dependsOn` is optional; output and metric references add dependencies automatically.
- `parameters` uses the same IDs and value types as `tools describe <tool-id>`.
- Relative paths resolve against the project root. The workspace policy still rejects paths outside the project or configured workspace roots.

## Output references

Every tool declares named output ports. A step binds a port to a downstream
parameter with a structured JSON object; references are not string templates.

| Reference | Meaning |
| --- | --- |
| `{"$output": "step.port"}` | The only artifact on a single-artifact port, or all artifacts on a `FILES` parameter |
| `{"$output": "step.port", "index": 0}` | Artifact at a zero-based index on a multi-artifact port |
| `{"$output": "step.port", "missing": "omit"}` | Omit the parameter when an optional port was not produced |
| `{"$metric": "step.key"}` | Numeric or text value from the step result metrics |
| `{"$runId": "step"}` | Run identifier of the referenced step |

Every port also declares how many artifacts it may carry:

| Cardinality | Allowed artifacts |
| --- | --- |
| `SINGLE` | exactly one |
| `OPTIONAL_SINGLE` | zero or one |
| `MULTIPLE` | one or more |
| `OPTIONAL_MULTIPLE` | zero or more |

A tool that does not declare outputs gets a fallback `out` port with
`OPTIONAL_SINGLE` cardinality. Plugins that can produce multiple files should
declare named ports; interactive tools declare no workflow output ports.

Every reference adds an implicit dependency. `dependsOn` is only needed for
ordering that has no data reference.

References are resolved before validation. A missing step, failed dependency,
undeclared port, missing artifact, ambiguous multi-file port, or missing metric
stops that step with a structured error.

For a multi-file port, bind the whole port to a `FILES` parameter:

```json
{"reads": {"$output": "split.parts"}}
```

For a single file, add an index:

```json
{"input": {"$output": "split.parts", "index": 0}}
```

## Execution rules

- Steps respect their dependencies, but independent branches run concurrently. Cycles and unknown dependencies are rejected before any job starts.
- Interactive tools cannot be automated workflow steps. Their result files remain available from the normal Results page, but they declare no workflow output ports.
- A workflow contains at most 100 steps. Each step has a one-hour timeout by default.
- Optional step fields:
  - `retry`: automatic retries after a failed execution.
  - `timeoutSeconds`: per-step timeout override.
  - `continueOnError`: per-step override of the workflow failure policy.
  - `when`: lightweight condition such as `{"$metric":"stats.sequences","gt":0}` or `{"$output":"split.parts","exists":true}`.
- With `continueOnError=false` (default), the first failure stops scheduling new steps and remaining steps are marked `SKIPPED`; independent steps already running may finish.
- With `continueOnError=true`, independent steps continue; steps that depend on a failed step are skipped.
- A condition that is false marks the step `SKIPPED` with `WORKFLOW_CONDITION_FALSE`.
- Partial completion is reported per step with `status`, `runId`, `outputs`, `metrics`, and `errorCode`.
- Every run writes a snapshot and result under `workflow-runs/<runId>/` in the project.

## CLI

```powershell
opentools --project C:\work\project workflow run C:\work\project\workflow.json --json
```

The JSON response includes per-step status and named outputs. A failed step exits with code 4; invalid workflow structure exits with code 2 or 4 depending on the error.

## MCP

Use the `opentools_run_workflow` tool with a workspace path:

```json
{"path": "workflow.json"}
```

The MCP tool returns the same per-step structure. Submit individual jobs when you need a custom client-side scheduler.

## GUI editor

Open **Workflows** in the main navigation to edit the same JSON format with a
live DAG preview:

- **New** loads a two-step template.
- **Examples...** loads a ready-to-edit workflow such as FASTA QC, FASTA Filter and Split, Local BLAST Review, Differential Expression, or GO Enrichment Review.
- The DAG canvas is editable: click a node to select it, drag it to change its
  position, and use **Add step**, **Edit step**, and **Delete step** to change
  the workflow. Step dialogs edit the ID, tool ID, dependencies, and parameters.
- **Validate** parses the JSON, checks duplicate IDs, missing dependencies, and
  cycles, then redraws the node graph.
- Visual edits and direct JSON edits stay in sync; the JSON remains the source
  of truth.
- **Save** writes the workflow under `workflows/<name>.json` in the current
  project; saved files appear in the left list.
- **Run** executes independent branches concurrently with the same output
  references, failure policy, validation, and job records as the CLI/MCP runner.
- **Run from here** reuses successful upstream outputs and runs the selected step
  plus its downstream steps.
- The run log and node colors show `SUCCEEDED`, `FAILED`, and `SKIPPED`; running
  nodes show live job progress.
- The **History** tab lists persisted runs under `workflow-runs/`, including
  counts and per-step statuses.
- Editing is locked while a workflow is running. The JSON remains the portable
  source of truth.

## Directory watch and schedules

Both features are **explicit opt-in CLI commands**; OpenTools never starts a
watcher or scheduler automatically.

### Watch a directory

```powershell
opentools --project C:\work\project workflow watch C:\work\incoming `
  --workflow workflows\import.json --pattern "*.fa" --max-runs 1
```

- The workflow can use `${watch.file}` and `${watch.name}` in parameter
  strings; the watcher substitutes the matched file before running.
- Matching uses a Java glob on the file name (default `*.fa`).
- A file must have a stable size for the debounce interval before it runs.
- `--max-runs 0` (default) watches until interrupted; `1` is useful for
  testing and one-shot drop folders.
- Watch and workflow paths must stay inside the allowed workspace.

### Run on an interval

```powershell
opentools --project C:\work\project workflow schedule `
  --workflow workflows\nightly.json --every-seconds 3600 --max-runs 1
```

- Runs immediately by default; use `--start-immediately=false` to wait one
  interval first.
- `--max-runs 0` runs until interrupted.
- There is no built-in cron parser; use the OS scheduler for calendar rules, or
  a short interval plus the workflow's own date logic.

### Operational notes

- A failed workflow returns a failed step summary; the watcher continues to the
  next file unless the process exits.
- The watcher handles create/modify events and ignores directories and
  non-matching names.
- These commands hold a project/runtime open for their lifetime; do not run two
  schedulers against the same output paths.

