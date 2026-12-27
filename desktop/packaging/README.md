# Control worker

Run `python3 desktop/packaging/isolate-worker-setup.py` once for a user installation with the Podman worker drop-in. This moves setup into a transient scope so the worker can stop without waiting for the container monitor and network helper. The script does not restart Control. The change takes effect at the next container setup.
