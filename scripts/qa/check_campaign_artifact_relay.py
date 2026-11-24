#!/usr/bin/env python3
"""Optional offline compatibility check of the retained, SHA-pinned relay handler.

Imports its definitions only; never runs main, reads its token or uses its base.
All artifacts, auth and sockets belong to a new synthetic loopback instance.
"""
import argparse
import hashlib
import http.client
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import threading
from unittest import mock

import campaign_artifact_upload as qa

RELAY_SHA = "13700b95129f1c167af2aa8e600c413edfb511dd152ae47cc9949724cd57aa6d"


def check(source, output_parent):
    source = Path(source)
    assert hashlib.sha256(source.read_bytes()).hexdigest() == RELAY_SHA, "frozen relay source mismatch"
    spec = importlib.util.spec_from_file_location("frozen_campaign2_relay", source)
    relay = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(relay)
    base = Path(tempfile.mkdtemp(prefix="frozen-relay-test-", dir=output_parent)).resolve()
    run, spool, artifacts = (base / name for name in ("run", "spool", "artifacts"))
    for path in (run, spool, artifacts):
        path.mkdir(mode=0o700)
    raw = b"FAILURES!!!\nOriginal failed stdout remains failed.\n"
    interface = dict(schema="control-perf-floating-run-v1", planned_sequence=11,
                     planned_attempt_id="synthetic-original-failure", raw_transcript_path="raw/original.txt")
    receipt = dict(terminal_status="known_exit", instrumentation_exit_code=1,
                   transcript_complete=True, unread_output_possible=False,
                   transcript_retention_failed=False, retention_bytes_at_risk=0,
                   receipt_persisted=True, raw_bytes=len(raw), raw_sha256=hashlib.sha256(raw).hexdigest(),
                   raw_transcript_path=interface["raw_transcript_path"])
    for name, value in (("run-interface.json", interface), ("orchestration.json", receipt), ("stdout.txt", raw)):
        path = run / name
        path.write_bytes(value if isinstance(value, bytes) else json.dumps(value).encode())
        path.chmod(0o600)
    auth = base / "synthetic-auth"
    token = hashlib.sha256(b"offline-relay-integration-only").hexdigest()
    auth.write_text("Authorization: Bearer " + token + "\n")
    auth.chmod(0o600)
    server = relay.Relay(("127.0.0.1", 0), relay.Handler)
    server.authorization = ("Bearer " + token).encode()
    server.dirfd = os.open(artifacts, os.O_RDONLY | os.O_DIRECTORY)
    thread = threading.Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()

    class LocalConnection(http.client.HTTPConnection):
        send = qa.IdleHTTPSConnection.send

    def connection():
        client = LocalConnection("127.0.0.1", server.server_port, timeout=qa.IDLE_SECONDS)
        client.auto_open = 0
        return client

    try:
        with mock.patch.object(qa, "OWNER", os.geteuid()), mock.patch.object(qa, "AUTH_FILE", str(auth)), \
                mock.patch.object(qa, "connection", connection):
            prepared = qa.prepare("11", run, spool)
            put = qa.dispatch("11", spool)
            assert put["outcome"] == "stored" and put["http_status"] == 201
            assert put["receipt"] == dict(qa.identity(prepared), status="stored")
            get = qa.dispatch("11", spool, reconcile=True)
            assert get["outcome"] == "reconciled" and get["http_status"] == 200
            assert (artifacts / prepared["filename"]).read_bytes() == (spool / "11" / prepared["filename"]).read_bytes()
            assert (run / "stdout.txt").read_bytes() == raw and prepared["instrumentation_exit_code"] == 1
            assert not (artifacts / (prepared["filename"] + ".part")).exists()
            try:
                qa.dispatch("11", spool)
            except FileExistsError:
                pass
            else:
                raise AssertionError("replay admitted")
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
        os.close(server.dirfd)
    result = dict(schema="control-campaign2-offline-relay-check-v1", passed=True,
                  relay_sha256=RELAY_SHA, fixture=str(base), checks=[
                      "exact_201_receipt", "separate_200_reconciliation", "compressed_bytes_equal",
                      "failed_stdout_preserved", "atomic_relay_commit", "local_replay_refused"],
                  cm_actions=0, deployed_relay_requests=0, public_https_qualified=False)
    with (base / "result.json").open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--relay-source", required=True)
    parser.add_argument("--output-parent", required=True, help="existing owned .tmp directory")
    args = parser.parse_args()
    print(json.dumps(check(args.relay_source, args.output_parent), sort_keys=True))
