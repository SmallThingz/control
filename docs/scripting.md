# Scripting Control tools

Put the JavaScript you want to run in the `js` tool's `code` field. Call tools as functions inside the script. Each result is an ordinary JavaScript value you can use in the next call. Only `code` is required.

This example checks the connection, lists the connected apps, and returns each app's first page of tool names. Send this body as `code` or save it as `catalog.js` for the shell example below.

```js
const status = await tools.mode();
if (!status.connected) return [];
const catalog = await tools.wait(await tools.apps.providers());
if (catalog.mcp_result?.status !== "ok") throw new Error("App discovery failed");
const pages = [];
for (const provider of catalog.mcp_result.value.providers) {
  const receipt = await tools.wait(await tools.apps.tools({
    provider: provider.id,
    route_ref: provider.route_ref
  }));
  const report = receipt.mcp_result;
  if (report?.status !== "ok") throw new Error("Could not read tools for " + provider.label);
  pages.push({ app: provider.label, tools: report.value.tools.map(tool => tool.name) });
}
return pages;
```

```sh
node scripts/control-mcp.mjs js catalog.js </dev/null | jq '.result'
```

The optional `input` field lets you pass in JSON you already have, such as output from a previous tool call. If `input` is an array of rows, the script can simply `return input.filter(row => row.enabled)`. For live queries, the script gets its data directly from the tool functions.

The available queries are `tools.mode()`, `tools.mcp_get(args)`, `tools.apps.providers()`, `tools.apps.discover()`, and `tools.apps.tools(args)`. Use `tools.wait(receipt)` for queued discoveries from the same script. The generic forms `tools.call(name, args)` and `tools.mcp("apps", operation, args)` support the same reads.

Each invocation has a fresh QuickJS runtime, an 8 MiB JavaScript heap and a 30-second deadline. Code, input and the returned JSON value each have a 64 KiB limit. Scripts use standard JavaScript promises and JSON. Node.js, browser APIs, timers, filesystem and network access are unavailable inside the runtime. There is no fixed number of queries per script. A script error or timeout can happen after an earlier tool has taken effect. For recovery, use that tool's normal receipt or request key.

## Ordered app batches

Call `mcp` with `source: "apps"` and `tool: "batch"` to run up to 32 tools on one connected app in order. Get the app's current `provider` ID and `route_ref` from `apps/providers`. Use `apps/tools` to find that app's actual tool names, arguments and result shapes.

For example, a notes integration that exposes `find_note` and `read_note` could find a note and read it in one request. The second call takes the first result's `structuredContent.id` as its `id` argument.

```json
{
  "source": "apps",
  "tool": "batch",
  "arguments": {
    "provider": "<id from providers>",
    "route_ref": "<route_ref from the same row>",
    "calls": [
      { "tool": "find_note", "arguments": { "title": "Shopping" } },
      { "tool": "read_note", "bindings": {
        "id": { "from": 0, "path": ["structuredContent", "id"] }
      } }
    ]
  }
}
```

Each binding fills one top-level argument. `from` is a zero-based index into earlier results. String path segments select object properties and integer segments select array elements. For example, `["content", 0, "text"]` selects the first text block. An empty path copies the entire result. JSON strings, numbers, booleans, nulls and nested values keep their types. A path can contain up to 16 segments. A bound argument cannot also have a literal value.

Read the queued job with `job`. On success, `mcp_result.value.results` contains the complete results in call order. If a step fails, `failed.index` and `failed.error` identify the first failure and `results` holds the completed prefix. Earlier changes can already have taken effect. A lost provider response or loss of authority can leave the overall outcome unknown. Check the receipt before deciding whether to submit more work. The existing 16 KiB request and report size limits also apply to batches and expanded arguments.

### Bash

With Node.js 22 or newer, `scripts/control-mcp.mjs` submits one operation and waits for its receipt. Set `CONTROL_MCP_URL` to the MCP endpoint and supply its existing bearer in the `RC_MCP_TOKEN` environment variable. For a local static connection this is the Client token. For a Cloudflare OAuth endpoint use an authorized OAuth access token. The default URL is `http://127.0.0.1:8766/mcp` on the machine running the client.

```sh
node scripts/control-mcp.mjs providers | jq -r '.providers[] | [.label, .id] | @tsv'

# Supply only the inner "arguments" object from the example above.
node scripts/control-mcp.mjs batch < calls.json > result.json &&
  note=$(jq -er '.results[1].content[0].text' result.json) &&
  printf '%s\n' "$note"
```

Use the JSON stream directly for multiline values whose trailing newlines matter. The client emits the completed prefix on a step failure and exits nonzero. It only polls an accepted job and never automatically resubmits a call. For ChatGPT's existing Control connection, invoke `apps/batch` through `mcp` directly.
