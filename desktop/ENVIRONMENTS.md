# Remote PCs

Use your own Cloud workspace first. Both main and dc-box use the user's CPU and RAM.

On Linux, enable pcs and keep the built-in Podman worker. Install Python 3 and OpenSSH. Use a trusted SSH alias with a verified host key, noninteractive authentication and Control on PATH. A managed workspace also needs remote Podman and an image containing control, sleep, sh and coreutils. Use a dedicated unprivileged account. No model turns are involved.

    control env add east build-host
    control env create west build-host registry.example.org/team/control:stable
    control env list
    control env status east
    control env exec west uname -a
    control env cp ./input west:/tmp/input
    control env cp west:/tmp/input east:/tmp/input
    control env cp east:/tmp/input ./output
    control env stop west
    control env start west
    control env stop west
    control env delete west --yes
    control env remove east

Use control env without arguments for help. Use control --config PATH env to specify another configuration. File copies require new destination files. Remote sources pass through private temporary storage on the coordinator. Archive directories first. Delete only removes stopped, matching labelled containers. Remove unregisters a bare host.

After membership changes, finish any resident commands and restart the Control user service. List and select workers with mcp(source=rd, tool=pc). Call context after switching. The host owns browser and desktop tools. Session IDs route to the worker that created them within the service lifetime. An unreachable worker returns an error. Restart after reconciling a disconnected worker.

Codex Cloud environment IDs are not SSH aliases. A registered, reachable host is required.
