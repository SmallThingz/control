"""Exercise the installed host entry point on two non-default IPv4 loopback ports."""
import contextlib
import http.client
import json
import os
import secrets
import socket
import subprocess
import sys
import time

binary = sys.argv[1]
env = {**os.environ, "RC_MCP_TOKEN": secrets.token_hex(32), "RC_PAIR_TOKEN": secrets.token_hex(32)}


def reject(mcp_port, pair_port, message):
    result = subprocess.run([binary], env={**env, "RC_MCP_PORT": mcp_port, "RC_PAIR_PORT": pair_port},
                            capture_output=True, text=True)
    assert result.returncode != 0 and message in result.stderr


for bad in ("0", "65536", "8080/tcp", "-1", ""):
    reject(bad, "8765", "RC_MCP_PORT must")
reject("8766", "+8765", "RC_PAIR_PORT must")
reject("65535", "65535", "must be distinct")
reject("1", "1", "must be distinct")

with contextlib.ExitStack() as reserved:
    ports = []
    sockets = []
    for _ in range(2):
        s = reserved.enter_context(socket.socket())
        s.bind(("127.0.0.1", 0))
        ports.append(s.getsockname()[1])
        sockets.append(s)
    assert not {8765, 8766}.intersection(ports)
    listener_env = {**env, "RC_MCP_PORT": str(ports[0]), "RC_PAIR_PORT": str(ports[1])}
    # Reserve the pairing port so startup fails after binding the MCP port.
    sockets[0].close()
    sockets[1].listen()
    collision = subprocess.run([binary], env=listener_env, capture_output=True, text=True)
    assert collision.returncode != 0 and "AddrInUse" in collision.stderr
    with socket.socket() as rebound:
        rebound.bind(("127.0.0.1", ports[0]))

server = subprocess.Popen([binary], env=listener_env,
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
try:
    with contextlib.ExitStack() as clients:
        mcp, pair = [clients.enter_context(contextlib.closing(http.client.HTTPConnection("127.0.0.1", p))) for p in ports]
        for client in (mcp, pair):
            while True:
                assert server.poll() is None, "Host bridge exited before both ports were available"
                try:
                    client.connect()
                    break
                except ConnectionRefusedError:
                    time.sleep(0.02)
        def post(client, path, data, token):
            client.request("POST", path, json.dumps(data), {"Authorization": "Bearer " + token,
                           "Accept": "application/json, text/event-stream", "Content-Type": "application/json"})
            response = client.getresponse()
            return response.status, response.read()
        assert post(mcp, "/mcp", {}, env["RC_PAIR_TOKEN"])[0] == 401
        assert post(pair, "/phone/session", {}, env["RC_MCP_TOKEN"])[0] == 401
        # Rejection can close the connection before the request body is drained.
        mcp.close()
        pair.close()
        code, body = post(pair, "/phone/session", {"targets": ["android"]}, env["RC_PAIR_TOKEN"])
        assert code == 200 and json.loads(body)["session"]
        code, body = post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
                          "protocolVersion": "2025-11-25", "capabilities": {},
                          "clientInfo": {"name": "rc-port-test", "version": "1"}}}, env["RC_MCP_TOKEN"])
        assert code == 200
        if not body.lstrip().startswith(b"{"):
            body = next(line[5:].strip() for line in body.splitlines() if line.startswith(b"data:") and line[5:].strip())
        assert json.loads(body)["result"]["serverInfo"]["name"] == "rc"
finally:
    if server.poll() is None:
        server.terminate()
    server.wait()
