# Control worker

Run `make -f desktop/packaging/Makefile isolate-worker-setup` once from the repository root (requires make and a native C++17 compiler) for a user installation with the Podman worker drop-in. This moves setup into a transient scope so the worker can stop without waiting for the container monitor and network helper. The script does not restart Control. The change takes effect at the next container setup.
