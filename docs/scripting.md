# Scripting Control tools

Send the script in `js.code`. Use `console.log(...values)` for text output and optionally `return` a JSON value. The reply includes `output` when the script logged anything. If it fails, check the reported source line when available and the `executed` counts before repeating an operation. A dispatch recorded as started with no known completion has an uncertain outcome.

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
node scripts/control-mcp.mjs js catalog.js | jq '.result'
```

For data you already have, put a literal in the script, for example `return [2, 5, 8].filter(n => n > 4)`.

The discovery queries are `tools.mode()`, `tools.mcp_get(args)`, `tools.apps.providers()`, `tools.apps.discover()`, and `tools.apps.tools(args)`. Use `tools.wait(receipt)` for queued discoveries from the same script. The generic forms `tools.call(name, args)` and `tools.mcp("apps", operation, args)` support the same reads.

Across calls in the same paired conversation, use `state.save(key, value, ttlSeconds)` and `state.load(key)` for temporary JSON. An omitted TTL gives 15 minutes. A TTL over 24 hours is capped and the reply recommends `memory` for long-lived data. Call `state.remove(key)` when finished. `state.history(limit?, before?)` returns your calls newest first, with `entries` and a `next_cursor` for the next page.

“Self” means the authenticated conversation. Workers that ChatGPT sends through the same conversation share its history and temporary key-value store. For separate histories, use separate conversations on the same phone pairing.

To share history from a separate conversation, the parent calls `state.history.invite("alpha")` and privately sends the single-use token to the child. The child calls `state.history.join(token)` using the same credential family and phone pairing. The parent can then call `state.history({includeSubagents:true, limit:10})` for its own calls and each directly joined child's calls since acceptance, newest first. Pass `next_cursor` as `before` for the next page. Each mixed entry has `source` set to `"self"` or `"subagent"`. A child entry also has the parent's display label in `subagent`.

The child can call `state.history.leave()` to remove its entries from the parent's view immediately. Ending the pairing clears invitations and sharing. Saved JSON stays private to each conversation.

Use an entry's `id` to fetch its retained row. For a joined child's entry, pass `{includeSubagents:true}` to both the page and the lookup. A missing or inaccessible ID returns `null`. The row's `arguments` and `result` contain the retained tool data when available.

```js
const options = {includeSubagents: true};
const [latest] = state.history({...options, limit: 1}).entries;
const row = latest && state.history.get(latest.id, options);
return row ? {arguments: row.arguments, result: row.result} : null;
```

For live output or input, send `{"code":"console.log('ready'); console.log(await stdin.read())","async":true}`. Keep the returned `run` in the same conversation and use the top-level `interact` tool:

1. Read with `{run, op:"read", cursor:0}` and advance to each `next_cursor`.
2. Send a chunk with `{run, op:"write", seq:0, text:"hello"}`. Increment `seq` for each accepted write or EOF. Retry an uncertain delivery with the same sequence and content.
3. Send `{run, op:"eof", seq:1}` if the script needs an end-of-input marker. Each `await stdin.read()` receives one chunk, then `null` at EOF.
4. Read through the closed empty page and check `answer` and `is_error`. Call `{run, op:"reap"}` to release it. To cancel early, use `op:"stop"` and wait for the terminal read before reaping.

Up to two scripts can run concurrently. Each gets a fresh QuickJS runtime with an 8 MiB heap, a 256 KiB stack and a 30-second deadline. Code and individual JSON values are limited to 64 KiB each. The total JSON exchanged with tool callbacks is limited to 4 MiB per script. Scripts support standard JavaScript promises and JSON. Node.js, browser APIs, timers, filesystem and network access are unavailable inside the runtime.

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

## Local browser apps

With the Android target enabled, an agent can publish a small site to **Browser → Apps**. For example, this QuickJS script creates a counter that remembers its value the next time the user opens it.

```js
const html = `<!doctype html><html lang="en"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Counter</title><main><h1>Counter</h1><button id="add">Add one</button>
<output id="count" aria-live="polite"></output></main>
<script>
  const count = document.getElementById("count");
  count.value = localStorage.getItem("count") || "0";
  document.getElementById("add").onclick = () => {
    count.value = String(Number(count.value) + 1);
    localStorage.setItem("count", count.value);
  };
</script></html>`;
const result = await tools.wait(await tools.sites.put({id: "counter", title: "Counter", html}));
return result.site_result ?? result.outcome;
```

Use `tools.sites.list({})` to discover apps, `read({id})` to inspect the HTML and HTTPS origin, and `remove({id})` to delete one. All four methods are under `tools.sites` and return receipts for `tools.wait`. Updating an ID preserves its origin and website storage. Removing and recreating it gives it a fresh origin.
