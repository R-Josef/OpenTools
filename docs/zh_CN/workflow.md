# 工作流

通过 CLI 或 MCP 运行按依赖排序的 JSON 工作流。每个步骤都是普通 OpenTools 任务，因此校验、工作区策略、作业、日志和结果清单全部沿用。成功步骤的产物可以传给后续步骤。

## 工作流文件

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

- `id` 必填且在同一工作流内唯一。
- `dependsOn` 可选；产物和指标引用会自动建立依赖。
- `parameters` 的参数 ID 与取值类型与 `tools describe <tool-id>` 一致。
- 相对路径按项目根解析；工作区策略仍会拒绝项目或已配置根之外的路径。

## 产物引用

每个工具声明命名输出端口。下游步骤用结构化 JSON 对象把端口绑定到参数，不再使用字符串模板。

| 引用 | 含义 |
| --- | --- |
| `{"$output": "step.port"}` | 单产物端口的唯一文件；绑定到 `FILES` 参数时表示全部文件 |
| `{"$output": "step.port", "index": 0}` | 多产物端口中按零基下标选择一个文件 |
| `{"$output": "step.port", "missing": "omit"}` | 可选端口未产出时省略该参数 |
| `{"$metric": "step.key"}` | 该步骤结果指标中的数值或文本 |
| `{"$runId": "step"}` | 被引用步骤的运行 ID |

每个端口还会声明允许的产物数量：

| 基数 | 允许的产物 |
| --- | --- |
| `SINGLE` | 恰好 1 个 |
| `OPTIONAL_SINGLE` | 0 或 1 个 |
| `MULTIPLE` | 1 个或多个 |
| `OPTIONAL_MULTIPLE` | 0 个或多个 |

未声明输出的工具会得到兜底的 `out` 端口，基数为 `OPTIONAL_SINGLE`。可能产生多个文件的插件应显式声明命名端口；交互式工具不声明工作流输出端口。

每个引用都会自动建立依赖。只有不存在数据引用的顺序约束才需要写 `dependsOn`。

引用在参数校验前解析。步骤不存在、依赖失败、端口未声明、产物缺失、多文件端口绑定到单文件参数或指标缺失时，该步骤以结构化错误结束。

多文件端口可以整体绑定到 `FILES` 参数：

```json
{"reads": {"$output": "split.parts"}}
```

单文件则加下标：

```json
{"input": {"$output": "split.parts", "index": 0}}
```

## 执行规则

- 步骤遵守依赖关系，但相互独立的分支会并行执行；循环依赖和未知依赖会在提交任何作业前被拒绝。
- 交互式工具不能作为自动化工作流步骤；其结果文件仍可在普通结果页面查看，但不声明工作流输出端口。
- 单个工作流最多 100 个步骤；每个步骤默认超时一小时。
- 可选的步骤字段：
  - `retry`：执行失败后的自动重试次数。
  - `timeoutSeconds`：单步骤超时覆盖。
  - `continueOnError`：单步骤失败策略覆盖。
  - `when`：轻量条件，例如 `{"$metric":"stats.sequences","gt":0}` 或 `{"$output":"split.parts","exists":true}`。
- `continueOnError=false`（默认）时首个失败会停止调度新步骤，其余步骤标记为 `SKIPPED`；已经在运行的独立步骤可以完成。
- `continueOnError=true` 时独立步骤继续；依赖失败步骤的步骤会被跳过。
- 条件为假时步骤标记为 `SKIPPED`，错误码 `WORKFLOW_CONDITION_FALSE`。
- 每个步骤返回 `status`、`runId`、`outputs`、`metrics` 和 `errorCode`，部分完成会被如实报告。
- 每次运行都会把快照和结果写入项目的 `workflow-runs/<runId>/`。

## CLI

```powershell
opentools --project C:\work\project workflow run C:\work\project\workflow.json --json
```

JSON 响应包含逐步骤状态和命名产物。步骤失败退出码为 4；工作流结构错误按错误类型返回 2 或 4。

## MCP

使用 `opentools_run_workflow` 工具，参数为工作区内的路径：

```json
{"path": "workflow.json"}
```

MCP 返回相同的逐步骤结构。需要自定义调度逻辑时，可以继续逐个提交作业。

## GUI 编辑器

在主界面打开 **工作流**，可以用同一个 JSON 格式编辑，并实时预览 DAG：

- **新建**：载入两步模板。
- **示例...**：载入可直接修改的常见工作流，例如 FASTA QC、FASTA Filter and Split、Local BLAST Review、Differential Expression、GO Enrichment Review。
- DAG 画布可直接编辑：点击节点选中、拖动节点调整位置，并用**添加步骤**、
  **编辑步骤**、**删除步骤**修改工作流；步骤对话框可编辑 ID、工具 ID、依赖和参数。
- **校验**：解析 JSON，检查重复 ID、缺失依赖和循环，然后重绘节点图。
- 可视化编辑与 JSON 编辑保持同步；JSON 仍是唯一来源。
- **保存**：写入当前项目的 `workflows/<name>.json`，左侧列表会显示已保存文件。
- **运行**：独立分支并行执行，产物引用、失败策略、参数校验和作业记录与 CLI/MCP 一致。
- **从选中步骤运行**：复用上游成功输出，只运行选中步骤及其下游。
- 运行日志和节点颜色显示 `SUCCEEDED`、`FAILED`、`SKIPPED`；运行中的节点显示实时进度。
- **历史**页签列出 `workflow-runs/` 中持久化的运行记录，包括计数和逐步骤状态。
- 运行期间编辑器锁定。JSON 始终是可移植的唯一来源。

## 目录监听与计划任务

两个功能都是**需要显式启用的 CLI 命令**；OpenTools 不会自动启动监听器或调度器。

### 监听目录

```powershell
opentools --project C:\work\project workflow watch C:\work\incoming `
  --workflow workflows\import.json --pattern "*.fa" --max-runs 1
```

- 工作流参数可以使用 `${watch.file}` 和 `${watch.name}`；监听器在运行前
  替换为匹配到的文件。
- 文件名用 Java glob 匹配（默认 `*.fa`）。
- 文件大小在 debounce 时间内稳定后才会触发。
- `--max-runs 0`（默认）持续监听；`1` 适合测试或一次性投放目录。
- 监听目录和工作流路径都必须位于允许的工作区内。

### 定时运行

```powershell
opentools --project C:\work\project workflow schedule `
  --workflow workflows\nightly.json --every-seconds 3600 --max-runs 1
```

- 默认立即运行一次；`--start-immediately=false` 先等待一个间隔。
- `--max-runs 0` 持续运行，直到中断。
- 没有内置 cron 解析；日历规则可用操作系统计划任务，或短间隔加工作流内
  日期判断。

### 运维注意

- 工作流失败会返回失败步骤汇总；监听器默认继续处理下一个文件，除非进程退出。
- 监听器处理 create/modify 事件，忽略目录和不匹配的文件名。
- 命令运行期间会持有项目和运行时；不要对同一输出路径启动两个调度器。

