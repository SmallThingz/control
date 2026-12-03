---
name: local-apps
description: Create and edit local apps with Android file and exec tools. On Home, choose Apps from the merged Browser / Apps group.
---

# Local browser apps

Create one directory per app under `<APP_FILES_DIR>/apps/<slug>/`. If the path still contains a placeholder, read this skill again with Android storage available. To create the example directory, call `exec` with these arguments and check the command exits successfully.

```json
{"mode":"android","executable":"/system/bin/mkdir","argv":["-p","apps/greeting"],"cwd":"<APP_FILES_DIR>"}
```

For direct MCP file operations, pass the resolved absolute app path to route automatically. Explicit `mode` or an existing `ctx` also works. Relative file paths require a `ctx`. A context from automatic `cd` is file-only. To reuse a directory for `exec`, call `cd` with an explicit `mode`. That context remains eligible for commands under its original UID and current grants. The app directory is private Control storage. For assets in scoped shared storage, **All Files** permission is required even with an explicit mode. Within shared storage’s Android directory, only `Android/media` is accessible. Existing staging in `/data/local/tmp` uses an explicit mode.

| Task | Tool and inputs |
| --- | --- |
| Create the entry page | Call `write` with `{"path":"<APP_FILES_DIR>/apps/greeting/index.html","text":"<!doctype html><title>Greeting</title><p>Hello</p>","expected_sha256":"missing"}`. |
| Edit an existing file | Call `read` with its absolute `path`. Pass the returned full-file digest as `expected_sha256` to `patch` or `write`. |
| Remove one file | Call `mcp` with `{source:"files",tool:"delete",arguments:{path,expected_sha256}}` using the file’s current digest. On success, `file_result.sha256` is the digest of the removed file. |
| Add an image | Call `mcp` with `source: "files"`, `tool: "upload"`, and the absolute destination `path` in `arguments`. Supply the native attachment in the top-level `file` field. |
| Inspect or export an asset | Call `files/image` or `files/download` through `mcp` with the absolute `path` in `arguments`. |

Check the returned job with its `id` and `receipt_proof`. Add optional `title.txt` for a library display name. Reference CSS, JavaScript and images relative to the page, for example `./style.css`, `./main.js` and `./images/icon.png`. Open the app from **Home → Apps**. The merged group lists **Browser** first, then **Apps**.

The QuickJS methods `tools.files.read(args)`, `tools.files.write(args)`, `tools.files.patch(args)`, and `tools.files.delete(args)` each return a job receipt. Pass an absolute `path` and omit both `mode` and `ctx` in each helper call. Wait for the result before using its digest. For example, to remove an obsolete stylesheet after reading its current hash:

```js
const path = "<APP_FILES_DIR>/apps/greeting/old.css";
const read = await tools.wait(await tools.files.read({path}));
if (read.file_result?.status !== "ok") return read;
const receipt = await tools.files.delete({path, expected_sha256: read.file_result.sha256});
return await tools.wait(receipt);
```

## Optional Termux backend

When the user explicitly opens an app, Control can launch its optional `start.sh` with existing Termux permission and native approval. Bash reads the script from standard input with working directory `/data/data/com.termux/files/home`. Its first argument (`$1`) is the exact synthetic HTTPS page origin without a trailing slash. Its second argument (`$2`) is the decimal port from `backend.port`, or an empty string if that file is absent.

For a web backend, declare one unprivileged port in `backend.port` and run the server in the foreground, bound to `127.0.0.1` on that port. Fetch the loopback endpoint directly from the page. The server should allow the exact origin from `$1` through CORS.

Closing the viewer, changing the app installation, or disabling Apps ends the backend process group. Resuming or recreating the viewer, or changing the app folder, does not relaunch it. Detached daemons are outside the managed process group.

For example, with Python installed in Termux, create these three files in the same app directory.

**backend.port**

```text
18765
```

**start.sh**

```sh
exec python - "$1" "$2" <<'PYTHON'
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

origin, port = sys.argv[1:]

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/hello" or self.headers.get("Origin") != origin:
            self.send_error(403)
            return
        self.send_response(200)
        self.send_header("Access-Control-Allow-Origin", origin)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.end_headers()
        self.wfile.write(b"Hello from Termux")

HTTPServer(("127.0.0.1", int(port)), Handler).serve_forever()
PYTHON
```

**index.html**

```html
<!doctype html>
<meta charset="utf-8">
<title>Loopback greeting</title>
<button id="load">Get greeting</button>
<output id="message" aria-live="polite"></output>
<script>
document.querySelector("#load").onclick = async () => {
  const message = document.querySelector("#message");
  try {
    const response = await fetch("http://127.0.0.1:18765/hello");
    if (!response.ok) throw new Error("Request failed");
    message.textContent = await response.text();
  } catch {
    message.textContent = "Could not reach the backend. Check that it started and try again.";
  }
};
</script>
```
