//! Reproduce the packaged Rust notices from Cargo's locked Android dependency graph.
//!
//! Run from the repository root with:
//! cargo run --locked --offline --manifest-path native/bridge/Cargo.toml --bin generate-notices
//! Pass `-- --output PATH` to inspect the generated notices without replacing the asset.

use anyhow::{Context, Result, bail, ensure};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    path::{Path, PathBuf},
    process::{Command, Stdio},
};

#[derive(Deserialize)]
struct Metadata {
    packages: Vec<Package>,
}

#[derive(Deserialize)]
struct Package {
    name: String,
    version: String,
    source: Option<String>,
    manifest_path: PathBuf,
    repository: Option<String>,
    license: Option<String>,
    license_file: Option<PathBuf>,
}

struct Notices {
    text: String,
    packages: usize,
    documents: usize,
}

fn add_text(path: &Path, texts: &mut BTreeMap<String, String>) -> Result<String> {
    let raw = fs::read_to_string(path)
        .with_context(|| format!("Reading license document {}", path.display()))?;
    // QuickJS distributes the Unicode data license in the generated table header.
    let raw = if path.ends_with("quickjs/libunicode-table.h") {
        let start = raw
            .find("UNICODE LICENSE V3")
            .context("Missing Unicode license")?;
        raw[start..]
            .split_once("*/")
            .context("Incomplete Unicode license")?
            .0
    } else {
        raw.as_str()
    };
    // Python's read_text uses universal newlines, and str.strip additionally
    // treats the four ASCII information separators as whitespace.
    let normalized = raw.replace("\r\n", "\n").replace('\r', "\n");
    // QuickJS and the cssparser MPL copies include incidental trailing spaces.
    let normalized = if path.ends_with("quickjs/LICENSE")
        || normalized.starts_with("Mozilla Public License Version 2.0")
    {
        normalized
            .lines()
            .map(str::trim_end)
            .collect::<Vec<_>>()
            .join("\n")
    } else {
        normalized
    };
    let text =
        normalized.trim_matches(|c: char| c.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&c));
    let digest = format!("{:x}", Sha256::digest(text.as_bytes()))[..16].to_owned();
    if let Some(previous) = texts.get(&digest) {
        ensure!(previous == text, "Duplicate document identifier");
    }
    texts.insert(digest.clone(), text.to_owned());
    let name = path
        .file_name()
        .and_then(|name| name.to_str())
        .context("License filename is not UTF-8")?;
    Ok(format!("{name} [{digest}]"))
}

fn generate(crate_dir: &Path, metadata: Metadata) -> Result<Notices> {
    let mut packages: Vec<_> = metadata
        .packages
        .into_iter()
        .filter(|package| package.source.as_deref().is_some_and(|s| !s.is_empty()))
        .collect();
    packages.sort_by(|a, b| (&a.name, &a.version).cmp(&(&b.name, &b.version)));
    let mut texts = BTreeMap::new();
    let mut lines = vec![
        "Phone bridge third-party notices".to_owned(),
        String::new(),
        "Adapted Streamable HTTP server code from codex-free (MIT).".to_owned(),
        add_text(&crate_dir.join("LICENSE.codex-free"), &mut texts)?,
        String::new(),
        "Android Rust runtime and build dependencies, as resolved by Cargo.lock.".to_owned(),
    ];
    for package in &packages {
        // These published workspace crates share the license in the top-level crate.
        let sibling_name = match package.name.as_str() {
            "jni-sys-macros" => Some("jni-sys"),
            "rquickjs-core" | "rquickjs-macro" | "rquickjs-sys" => Some("rquickjs"),
            _ => None,
        };
        let license_package = if let Some(name) = sibling_name {
            packages
                .iter()
                .find(|sibling| {
                    sibling.name == name
                        && sibling.version == package.version
                        && sibling.repository == package.repository
                })
                .with_context(|| {
                    format!(
                        "Missing matching {name} license sibling for {}",
                        package.name
                    )
                })?
        } else {
            package
        };
        let folder = license_package
            .manifest_path
            .parent()
            .context("Package manifest has no parent directory")?;
        let mut files = BTreeSet::new();
        for entry in fs::read_dir(folder)
            .with_context(|| format!("Reading license directory {}", folder.display()))?
        {
            let path = entry?.path();
            let name = path
                .file_name()
                .and_then(|name| name.to_str())
                .context("License filename is not UTF-8")?
                .to_uppercase();
            if path.is_file()
                && [
                    "LICENSE",
                    "LICENCE",
                    "COPYING",
                    "NOTICE",
                    "UNLICENSE",
                    "PATENTS",
                ]
                .iter()
                .any(|prefix| name.starts_with(prefix))
            {
                files.insert(path);
            }
        }
        if let Some(file) = &package.license_file
            && !file.as_os_str().is_empty()
        {
            files.insert(folder.join(file));
        }
        if package.name == "rquickjs-sys" {
            let root = package
                .manifest_path
                .parent()
                .context("Missing sys crate directory")?;
            files.insert(root.join("quickjs/LICENSE"));
            files.insert(root.join("quickjs/libunicode-table.h"));
        }
        // These releases declare SPDX licenses but omit standalone license files.
        // Reuse the matching unmodified license text from this same locked graph.
        let omitted = match (
            package.name.as_str(),
            package.version.as_str(),
            package.license.as_deref(),
        ) {
            ("flatbuffers", "25.12.19", Some("Apache-2.0")) => Some((
                "anyhow",
                "LICENSE-APACHE",
                "Copyright 2018 Google Inc. All rights reserved.",
            )),
            ("seahash", "4.1.0", Some("MIT")) => {
                Some(("anyhow", "LICENSE-MIT", "Authors: ticki and Tom Almeida"))
            }
            ("selectors", "0.32.0", Some("MPL-2.0")) => {
                Some(("adblock", "LICENSE", "Servo project contributors"))
            }
            _ => None,
        };
        if let Some((source, name, _)) = omitted {
            let root = packages
                .iter()
                .find(|other| other.name == source)
                .and_then(|other| other.manifest_path.parent())
                .with_context(|| format!("Missing {source} license text for {}", package.name))?;
            files.insert(root.join(name));
        }
        ensure!(
            !files.is_empty(),
            "Missing license documents for {}",
            package.name
        );
        let references = files
            .iter()
            .map(|path| add_text(path, &mut texts))
            .collect::<Result<Vec<_>>>()?;
        let license = package
            .license
            .as_deref()
            .filter(|s| !s.is_empty())
            .unwrap_or("see license file");
        let repository = package
            .repository
            .as_deref()
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
            .unwrap_or_else(|| format!("https://crates.io/crates/{}", package.name));
        lines.extend([
            String::new(),
            format!("{} {} ({license})", package.name, package.version),
            repository,
            references.join(", "),
        ]);
        if let Some((_, _, attribution)) = omitted {
            lines.push(attribution.to_owned());
        }
        if license.contains("MPL-2.0") {
            lines.push(format!(
                "Unmodified source: https://crates.io/api/v1/crates/{}/{}/download",
                package.name, package.version
            ));
        }
    }
    for (digest, text) in &texts {
        lines.extend([String::new(), format!("--- [{digest}] ---"), text.clone()]);
    }
    Ok(Notices {
        text: lines.join("\n") + "\n",
        packages: packages.len(),
        documents: texts.len(),
    })
}

fn main() -> Result<()> {
    let crate_dir = Path::new(env!("CARGO_MANIFEST_DIR"));
    let mut output = crate_dir.join("../../app/src/main/assets/licenses/phone-bridge/NOTICE.txt");
    let mut args = std::env::args_os().skip(1);
    if let Some(option) = args.next() {
        if option != "--output" {
            bail!("Usage: generate-notices [--output PATH]");
        }
        output = args.next().context("--output requires a path")?.into();
        ensure!(
            args.next().is_none(),
            "Usage: generate-notices [--output PATH]"
        );
    }
    let metadata = Command::new(std::env::var_os("CARGO").unwrap_or_else(|| "cargo".into()))
        .args([
            "metadata",
            "--locked",
            "--offline",
            "--format-version",
            "1",
            "--filter-platform",
            "aarch64-linux-android",
        ])
        .current_dir(crate_dir)
        .stderr(Stdio::inherit())
        .output()
        .context("Running cargo metadata")?;
    ensure!(metadata.status.success(), "cargo metadata failed");
    let notices = generate(crate_dir, serde_json::from_slice(&metadata.stdout)?)?;
    if let Some(parent) = output.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent)?;
    }
    fs::write(&output, notices.text)
        .with_context(|| format!("Writing notices to {}", output.display()))?;
    println!(
        "Packaged {} locked dependencies and {} distinct license documents",
        notices.packages, notices.documents
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture() -> tempfile::TempDir {
        let root = tempfile::tempdir().unwrap();
        fs::write(root.path().join("LICENSE.codex-free"), "Shared\n").unwrap();
        root
    }

    fn package(root: &Path, name: &str, version: &str) -> Package {
        let folder = root.join(format!("{name}-{version}"));
        fs::create_dir_all(&folder).unwrap();
        Package {
            name: name.into(),
            version: version.into(),
            source: Some("registry+fixture".into()),
            manifest_path: folder.join("Cargo.toml"),
            repository: None,
            license: None,
            license_file: None,
        }
    }

    fn write(package: &Package, file: &str, text: &str) {
        let path = package.manifest_path.parent().unwrap().join(file);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, text).unwrap();
    }

    #[test]
    fn normalizes_python_newlines_and_whitespace_and_checks_collisions() {
        let root = fixture();
        let path = root.path().join("LICENSE");
        fs::write(&path, "\u{1c}\u{85} \r\nAlpha\rBeta\r\nGamma\u{a0}\u{1f}").unwrap();
        let mut texts = BTreeMap::new();
        let reference = add_text(&path, &mut texts).unwrap();
        assert_eq!(texts.values().next().unwrap(), "Alpha\nBeta\nGamma");
        fs::write(&path, "Alpha\nBeta\nGamma\n").unwrap();
        assert_eq!(add_text(&path, &mut texts).unwrap(), reference);
        assert_eq!(texts.len(), 1);
        *texts.values_mut().next().unwrap() = "different".into();
        assert_eq!(
            add_text(&path, &mut texts).unwrap_err().to_string(),
            "Duplicate document identifier"
        );
    }

    #[test]
    fn orders_packages_files_and_documents_and_deduplicates() {
        let root = fixture();
        let mut older = package(root.path(), "alpha", "1.2");
        older.license_file = Some("legal/custom.txt".into());
        write(&older, "legal/custom.txt", "Other");
        let mut newer = package(root.path(), "alpha", "1.10");
        newer.license = Some("MIT".into());
        newer.repository = Some("https://example.test/alpha".into());
        newer.license_file = Some("LICENSE".into());
        for file in [
            "notice",
            "UNLICENSE",
            "PATENTS",
            "LICENSE",
            "LICENCE",
            "COPYING",
        ] {
            write(&newer, file, " Shared\r\n");
        }
        write(&newer, "LICENSE-directory/ignored", "not top level");
        write(&newer, "readme", "not a license");
        let mut local = package(root.path(), "local", "0");
        local.source = None;
        let mut empty_source = package(root.path(), "empty", "0");
        empty_source.source = Some(String::new());
        let notices = generate(
            root.path(),
            Metadata {
                packages: vec![older, local, newer, empty_source],
            },
        )
        .unwrap();
        assert_eq!(notices.packages, 2);
        assert_eq!(notices.documents, 2);
        let shared = format!("{:x}", Sha256::digest(b"Shared"))[..16].to_owned();
        let other = format!("{:x}", Sha256::digest(b"Other"))[..16].to_owned();
        let mut expected = format!(
            "Phone bridge third-party notices\n\nAdapted Streamable HTTP server code from codex-free (MIT).\nLICENSE.codex-free [{shared}]\n\nAndroid Rust runtime and build dependencies, as resolved by Cargo.lock.\n\nalpha 1.10 (MIT)\nhttps://example.test/alpha\nCOPYING [{shared}], LICENCE [{shared}], LICENSE [{shared}], PATENTS [{shared}], UNLICENSE [{shared}], notice [{shared}]\n\nalpha 1.2 (see license file)\nhttps://crates.io/crates/alpha\ncustom.txt [{other}]\n"
        );
        let mut documents = [(shared, "Shared"), (other, "Other")];
        documents.sort();
        for (digest, text) in documents {
            expected.push_str(&format!("\n--- [{digest}] ---\n{text}\n"));
        }
        assert_eq!(notices.text, expected);
    }

    #[test]
    fn macros_use_only_matching_version_and_repository_sibling() {
        let root = fixture();
        let mut sibling = package(root.path(), "jni-sys", "0.4.1");
        sibling.repository = Some("https://example.test/jni".into());
        write(&sibling, "LICENSE", "Shared");
        write(&sibling, "legal/custom.txt", "Sibling license");
        let mut macros = package(root.path(), "jni-sys-macros", "0.4.1");
        macros.repository = sibling.repository.clone();
        macros.license_file = Some("legal/custom.txt".into());
        write(&macros, "LICENSE", "Must not use the macro folder");
        let mut wrong_repo = package(root.path(), "jni-sys", "0.4.1");
        wrong_repo.repository = Some("https://example.test/other".into());
        wrong_repo.manifest_path = root.path().join("wrong-repo/Cargo.toml");
        write(&wrong_repo, "NOTICE", "Wrong repository");
        let wrong_version = package(root.path(), "jni-sys", "0.3.1");
        write(&wrong_version, "NOTICE", "Wrong version");
        let notices = generate(
            root.path(),
            Metadata {
                packages: vec![macros, wrong_version, wrong_repo, sibling],
            },
        )
        .unwrap();
        let section = notices
            .text
            .split("jni-sys-macros 0.4.1")
            .nth(1)
            .unwrap()
            .split("\n\n")
            .next()
            .unwrap();
        assert!(section.contains("LICENSE ["));
        assert!(section.contains("custom.txt ["));
        assert!(!section.contains("NOTICE ["));
        assert!(!notices.text.contains("Must not use the macro folder"));
    }

    #[test]
    fn rejects_missing_documents_siblings_and_invalid_utf8() {
        let root = fixture();
        let missing = package(root.path(), "missing", "1");
        assert!(
            generate(
                root.path(),
                Metadata {
                    packages: vec![missing]
                }
            )
            .err()
            .unwrap()
            .to_string()
            .contains("Missing license documents for missing")
        );
        let macros = package(root.path(), "jni-sys-macros", "1");
        assert!(
            generate(
                root.path(),
                Metadata {
                    packages: vec![macros]
                }
            )
            .err()
            .unwrap()
            .to_string()
            .contains("Missing matching jni-sys")
        );
        let mut explicit = package(root.path(), "explicit", "1");
        explicit.license_file = Some("absent.txt".into());
        assert!(
            generate(
                root.path(),
                Metadata {
                    packages: vec![explicit]
                }
            )
            .is_err()
        );
        fs::write(root.path().join("LICENSE.codex-free"), [0xff]).unwrap();
        assert!(generate(root.path(), Metadata { packages: vec![] }).is_err());
    }
}
