---
name: local-apps
description: Create and edit local apps with Android file and exec tools. On Home, choose Apps from the merged Browser / Apps group.
---

# Local apps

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

Closing the viewer ends a backend started by that viewer. A foreground process in the managed group receives the lease shutdown. Keep the backend in the foreground so its lifetime follows the lease. Opening an app can also attach to an already running boot-started backend for the same revision.

With Python installed in Termux, create the following `backend.port` and `start.sh`, then choose one of the two entry files below. The server handles both the web greeting and the native form.

**backend.port**

```text
18765
```

**start.sh**

```sh
exec python - "$1" "$2" <<'PYTHON'
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs

origin, port = sys.argv[1:]

class Handler(BaseHTTPRequestHandler):
    def form_request(self):
        if self.path == "/action" and self.headers.get("Origin") == origin:
            return True
        self.send_error(403)
        return False

    def do_OPTIONS(self):
        if not self.form_request():
            return
        if self.headers.get("Access-Control-Request-Method") != "POST":
            self.send_error(405)
            return
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", origin)
        self.send_header("Access-Control-Allow-Methods", "POST")
        self.end_headers()

    def do_POST(self):
        if not self.form_request():
            return
        try:
            size = int(self.headers.get("Content-Length", ""))
            if not 0 <= size <= 65536:
                raise ValueError()
            fields = parse_qs(self.rfile.read(size).decode(), keep_blank_values=True, max_num_fields=32)
        except ValueError:
            self.send_error(400)
            return
        greeting = "Hello, " + fields.get("name", ["friend"])[0]
        if fields.get("upper") == ["true"]:
            greeting = greeting.upper()
        self.send_response(200)
        self.send_header("Access-Control-Allow-Origin", origin)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.end_headers()
        self.wfile.write(greeting.encode())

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

**drawing.ui**

Use this entry in a folder without `index.html`. Control prefers the HTML entry when both exist. Save the form as UTF-8 JSON, up to 64 KiB. This example submits to the same server on the declared port.

```json
{
  "layout": "detail",
  "groups": [{"id": "greeting", "label": "Greeting"}],
  "inputs": [
    {"id": "name", "group": "greeting", "label": "Name", "type": "text", "default": "Ada"},
    {"id": "upper", "group": "greeting", "label": "Uppercase", "type": "toggle", "default": false}
  ],
  "submit": "Preview greeting"
}
```

Supply `inputs` and a nonblank `submit` label. Optional `layout` accepts `detail`. Declare up to 16 groups and 32 inputs. Each input needs a unique `id` starting with an ASCII letter, followed by letters, digits or underscores, up to 64 characters total. Its optional `group` must match a declared group ID. Labels are plain text up to 160 characters. Use only the fields defined for the selected type.

| Input type | Default and supported fields |
| --- | --- |
| `text` | String of up to 1024 characters. |
| `toggle` | Boolean. The submitted value is `true` or `false`. |
| `number` | Finite JSON number with optional numeric `min` and `max`. The submitted text must be within bounds. |
| `choice` | String matching one of up to 16 `options`. Each option has a unique nonblank string `value` and a display `label`. The backend receives the value. |
| `slider` | Integer `min`, `max` and default. Optional positive integer `step` defaults to 1. Valid values start at `min` and advance by whole steps, up to 10,000 intervals. |

To show two sliders on one track, add a top-level `ranges` array. This complete form submits `resume=60&stop=80` at its defaults.

```json
{
  "submit": "Apply window",
  "inputs": [
    {"id": "resume", "label": "Resume at", "type": "slider", "min": 0, "max": 100, "step": 5, "default": 60},
    {"id": "stop", "label": "Stop at", "type": "slider", "min": 0, "max": 100, "step": 5, "default": 80}
  ],
  "ranges": [
    {"id": "window", "label": "Charge window", "lower": "resume", "upper": "stop", "minGap": 5, "unit": "%"}
  ]
}
```

Give each range a unique `id`, a `label`, and two distinct slider input IDs. The endpoints must share a group (or both be ungrouped), minimum, maximum and step. Each input can belong to one range. The span must be positive, fit in a signed 32-bit integer and contain a whole number of steps. Optional `minGap` defaults to zero and must be a nonnegative multiple of the step. The defaults and restored values must satisfy `upper - lower >= minGap`. Optional `unit` adds a plain-text suffix of up to 24 characters to the display. Moving either thumb edits the form. Tapping the action submits both values under their original input IDs.

Control keeps edits in the displayed form. Opening, editing and resuming submit nothing. With an approved, ready backend, tapping the action sends `OPTIONS /action` with the exact `Origin` and requested method `POST`. Return a 2xx response allowing that exact origin and method. Control then sends one `application/x-www-form-urlencoded` POST of input IDs and string values, up to 64 KiB encoded. Return 2xx, the exact `Access-Control-Allow-Origin`, and up to 16 KiB of UTF-8 `text/plain` for the read-only result. Each phase has a 10-second call timeout. Redirects and automatic POST retries are disabled. Pausing or replacing the form cancels pending delivery. A server that already received the POST may have applied it.

## Optional startup after reboot

Add an `autostart` file containing `boot` (an optional final LF or CRLF is accepted) alongside `start.sh`. Open the app and review the native approval showing the script, port and boot scope. Control can hold up to eight such approvals, each tied to the installation, script and port. Review or remove an approval in **Home → Apps → Boot startup approvals**.

Startup is eligible after reboot when Control restores a connected background session with the Termux target, the phone is unlocked, notifications are available, Local Apps is enabled, and Termux command access is available. Control attempts at most one automatic dispatch per approved installation per boot. It starts the backend in the background and leaves the form closed. Closing an attached viewer releases that viewer’s connection. Stopping Control, disabling Local Apps or revoking boot approval stops the boot-owned backend. A new installation, script or port needs fresh approval.
