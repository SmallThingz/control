fn main() {
    println!("cargo:rerun-if-changed=src/transport/registration.capnp");
    capnpc::CompilerCommand::new()
        .src_prefix("src/transport")
        .file("src/transport/registration.capnp")
        .run()
        .expect("compile Cloudflare registration schema");
    println!("cargo:rerun-if-changed=tunnel");
    let out = std::env::var("OUT_DIR").unwrap();
    let status = std::process::Command::new("go")
        .current_dir("tunnel")
        .args([
            "build",
            "-mod=readonly",
            "-trimpath",
            "-ldflags=-s -w",
            "-buildmode=c-archive",
            "-o",
            &format!("{out}/libcontrol_tunnel.a"),
            ".",
        ])
        .status()
        .expect("Go with cgo is required to build the embedded OpenAI transport");
    assert!(status.success());
    println!("cargo:rustc-link-search=native={out}");
    println!("cargo:rustc-link-lib=static=control_tunnel");
}
