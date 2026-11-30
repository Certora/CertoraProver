# metadata_build

Soroban build without a build script: cargo driven from `[package.metadata.certora]`, the artifact
inferred from `cargo metadata` plus the triple and profile, the upload assembled from dep-info and
workspace metadata.

Layout and what each piece exercises:

- `Cargo.toml`: virtual workspace root, so there is no root package. Reported as `workspace_root`,
  hence the project directory and the parent of `target/`. Holds the profiles, including the custom
  `certora` profile.
- `rust-toolchain.toml`: above the package, found by the ancestor walk, installs the wasm target.
- `.cargo/config.toml`: above the package too; carries `-C link-arg=--allow-undefined` so a manual
  `cargo build --target wasm32-unknown-unknown --features certora` links on Rust 1.96 and later. The prover
  passes the same flag itself, so delete this file to confirm its flags alone carry the build.
- `constants/`: sibling path crate providing `constants::ANSWER == 42`; reaches the upload only through
  the dep-info and `cargo metadata`.
- `bystander/`: a member nothing depends on. Cargo loads its manifest anyway and checks its targets'
  entry files exist, so `Cargo.toml`, `src/lib.rs`, `src/main.rs` and `build.rs` must be uploaded for a
  rebuild to load the workspace, while `src/extra.rs` must not be.
- `contract/`: the contract, package name `metadata-build-contract` so the dash-to-underscore rule is
  exercised. Its manifest sets all four metadata keys: `sources`, `target`, `profile`, `rustflags`.
- `contract/Default.conf`: run from `contract/`; the nearest manifest is the package.
- `Manifest.conf`: run from this directory; selects the package with `cargo_manifest_path` and passes
  an extra feature through `cargo_features`. Without `cargo_manifest_path` it would still work, by the
  single-cdylib fallback, since `constants` is a plain lib.

Runs:

    cd contract && certoraSorobanProver Default.conf
    certoraSorobanProver Manifest.conf

Expected cargo invocation, from either conf:

    cargo build --manifest-path <root>/contract/Cargo.toml --lib --target wasm32-unknown-unknown \
        --profile certora --features "certora [extra]"
    RUSTFLAGS="-C strip=none -C debuginfo=2 -C link-arg=--allow-undefined -C overflow-checks=on"

Expected artifact: `target/wasm32-unknown-unknown/certora/metadata_build_contract.wasm`, with
`metadata_build_contract.d` beside it.

Expected `.certora_internal/latest/.certora_sources`, for the run from `contract/`:

    run.conf  .project_directory  Cargo.toml  Cargo.lock  rust-toolchain.toml  .cargo/config.toml
    constants/Cargo.toml  constants/src/lib.rs
    bystander/Cargo.toml  bystander/build.rs  bystander/src/lib.rs  bystander/src/main.rs
    contract/.cwd  contract/Cargo.toml  contract/Default.conf  contract/src/**
    target/wasm32-unknown-unknown/certora/metadata_build_contract.wasm

For the run from the root, `.cwd` moves up next to `.project_directory` and `Manifest.conf` is included.
