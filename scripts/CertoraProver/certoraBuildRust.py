#     The Certora Prover
#     Copyright (C) 2025  Certora Ltd.
#
#     This program is free software: you can redistribute it and/or modify
#     it under the terms of the GNU General Public License as published by
#     the Free Software Foundation, version 3 of the License.
#
#     This program is distributed in the hope that it will be useful,
#     but WITHOUT ANY WARRANTY; without even the implied warranty of
#     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
#     GNU General Public License for more details.
#
#     You should have received a copy of the GNU General Public License
#     along with this program.  If not, see <https://www.gnu.org/licenses/>.

from __future__ import annotations

import sys
from pathlib import Path

scripts_dir_path = Path(__file__).parent.parent.resolve()  # containing directory
sys.path.insert(0, str(scripts_dir_path))

import glob
import json
import os
import shutil
import subprocess
import time
import logging
from collections.abc import Iterable, Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Set, Dict, cast

from CertoraProver.certoraBuild import build_source_tree
from CertoraProver.certoraContextClass import CertoraContext
from CertoraProver.certoraParseBuildScript import run_rust_build, RustBuild, apply_build_result
import CertoraProver.certoraContextAttributes as Attrs
from Shared import certoraUtils as Util


log = logging.getLogger(__name__)


def build_rust_project(context: CertoraContext, timings: Dict) -> None:
    """
    Compile the Rust artefact and record elapsed time in *timings*.

    Args:
        context: The CertoraContext object containing the configuration.
        timings: A dictionary to store timing information.
    """
    log.debug("Build Rust target")
    start = time.perf_counter()
    set_rust_build_directory(context)
    timings["buildTime"] = round(time.perf_counter() - start, 4)
    if context.test == str(Util.TestValue.AFTER_BUILD):
        raise Util.TestResultsReady(context)


def set_rust_build_directory(context: CertoraContext) -> None:
    if not context.files:
        build_rust_app(context)

    copy_files_to_build_dir(context)

    sources: Set[Path] = set()
    collect_files_from_rust_sources(context, sources)

    try:
        # Create generators
        build_source_tree(sources, context)

    except Exception as e:
        raise Util.CertoraUserInputError(f"Collecting build files failed with the exception: {e}")


def build_rust_app(context: CertoraContext) -> None:
    assert not context.files, "build_rust_app: expecting files to be empty"
    if Attrs.is_soroban_app() and not context.build_script:
        build_soroban_package(context)
        return
    if context.build_script:
        build_command = [context.build_script, '--json', '-l']
        feature_flag = '--cargo_features'
    else:  # cargo
        build_command = ["cargo", "certora-sbf", '--json']
        feature_flag = '--features'
        if context.cargo_tools_version:
            build_command.extend(["--tools-version", context.cargo_tools_version])
        context.rust_project_directory = Util.find_nearest_cargo_toml()

    if getattr(context, 'solana_sbf_arch', None) is not None:
        build_command.extend(["--arch", context.solana_sbf_arch])

    if context.cargo_features is not None:
        build_command.append(feature_flag)
        build_command.append(' '.join(context.cargo_features))

    if context.test == str(Util.TestValue.SOLANA_BUILD_CMD):
        raise Util.TestResultsReady(build_command)

    run_rust_build(context, build_command)


SOROBAN_DEFAULT_TARGET = "wasm32-unknown-unknown"
SOROBAN_DEFAULT_PROFILE = "release"
SOROBAN_DEFAULT_SOURCES = ["src/**/*.rs"]
# The prover reads function names and debug info out of the wasm, which a release profile normally strips. The cvlr
# hooks (CVT_assert and friends) are plain `extern "C"` declarations that the prover resolves, and since Rust 1.96
# wasm-ld no longer turns such undefined functions into imports unless told to.
SOROBAN_RUSTFLAGS = ["-C", "strip=none", "-C", "debuginfo=2", "-C", "link-arg=--allow-undefined"]
CERTORA_FEATURE = "certora"


@dataclass(frozen=True)
class SorobanBuildSettings:
    """
    What `[package.metadata.certora]` may say about building a contract. Everything cargo has its own knob for is
    left to cargo, the toolchain above all: `rust-toolchain.toml` and `.cargo/config.toml` are read from the working
    directory as for any cargo invocation.
    """
    target: str
    profile: str
    rustflags: list[str]
    sources: list[str]

    @staticmethod
    def from_package(package: dict[str, Any]) -> SorobanBuildSettings:
        certora = (package.get("metadata") or {}).get("certora") or {}
        if not isinstance(certora, dict):
            raise Util.CertoraUserInputError(f"[package.metadata.certora] of {package['name']} must be a table")
        return SorobanBuildSettings(
            target=metadata_string(certora, "target", os.environ.get("CARGO_BUILD_TARGET", SOROBAN_DEFAULT_TARGET)),
            profile=metadata_string(certora, "profile", SOROBAN_DEFAULT_PROFILE),
            rustflags=metadata_strings(certora, "rustflags", []),
            sources=metadata_strings(certora, "sources", SOROBAN_DEFAULT_SOURCES),
        )


def metadata_string(table: dict[str, Any], key: str, default: str) -> str:
    value = table.get(key, default)
    if not isinstance(value, str) or not value:
        raise Util.CertoraUserInputError(f"[package.metadata.certora] {key} must be a non-empty string, got {value!r}")
    return value


def metadata_strings(table: dict[str, Any], key: str, default: list[str]) -> list[str]:
    value = table.get(key, default)
    if not isinstance(value, list) or not all(isinstance(item, str) for item in value):
        raise Util.CertoraUserInputError(f"[package.metadata.certora] {key} must be a list of strings, got {value!r}")
    return value


def build_soroban_package(context: CertoraContext) -> None:
    """
    Build a Soroban contract with plain cargo, configured from `[package.metadata.certora]` in its manifest, and
    locate the wasm where cargo's target directory layout puts it. The Soroban counterpart of `cargo certora-sbf`:
    no build script, cargo's own output when the build fails, and the dep-info beside the artifact.
    """
    manifest = soroban_manifest(context)
    try:
        metadata = run_cargo_metadata(manifest)
    except CargoMetadataError as e:
        raise Util.CertoraUserInputError(str(e)) from e
    package = select_package(manifest, metadata)
    lib_target = cdylib_target(package)
    if lib_target is None:
        raise Util.CertoraUserInputError(f"package {package['name']} has no cdylib target; a Soroban contract needs "
                                         f"`crate-type = [\"cdylib\"]` in its [lib] section")
    settings = SorobanBuildSettings.from_package(package)
    package_manifest = Path(package["manifest_path"])

    run_cargo_build(context, package_manifest, settings)

    artifact = expected_artifact(Path(metadata["target_directory"]), lib_target["name"], settings.target,
                                 settings.profile, ".wasm")
    if not artifact.is_file():
        raise Util.CertoraUserInputError(
            f"cargo reported success but {artifact} does not exist. The path was expected from the target directory "
            f"{metadata['target_directory']}, the target {settings.target}, the profile {settings.profile} and the "
            f"lib target {lib_target['name']}; check [package.metadata.certora] or use a build script")

    workspace_root = Path(metadata["workspace_root"])
    package_root = Path(os.path.relpath(package_manifest.parent, workspace_root))
    sources = [str(package_root / source) for source in settings.sources] + [Util.CARGO_TOML_FILE]
    apply_build_result(context, RustBuild(project_directory=workspace_root, sources=sources, executable=artifact))

    if context.test == str(Util.TestValue.AFTER_BUILD_RUST):
        raise Util.TestResultsReady(context)


def soroban_manifest(context: CertoraContext) -> Path:
    """The manifest a cargo build from the working directory would use, unless the conf names one."""
    if manifest_path := getattr(context, 'cargo_manifest_path', None):
        return Path(manifest_path).resolve()
    manifest = Util.find_nearest_cargo_toml()
    if manifest is None:
        raise Util.CertoraUserInputError("No Cargo.toml found in the working directory or its parents; run from the "
                                         "contract's directory, or set 'cargo_manifest_path', 'build_script' or "
                                         "'files'")
    return manifest.resolve()


def select_package(manifest: Path, metadata: dict[str, Any]) -> dict[str, Any]:
    """
    The package the manifest belongs to. A workspace manifest with no package of its own stands for the one contract
    in the workspace, as it does for `cargo certora-sbf`.
    """
    packages = metadata["packages"]
    for package in packages:
        if Path(package["manifest_path"]).resolve() == manifest:
            return package
    contracts = [package for package in packages if cdylib_target(package) is not None]
    if len(contracts) == 1:
        return contracts[0]
    names = ", ".join(package["name"] for package in contracts) or "none"
    raise Util.CertoraUserInputError(
        f"{manifest} is a workspace manifest and its workspace has {len(contracts)} packages with a cdylib target "
        f"({names}); run from the contract's directory or set 'cargo_manifest_path'")


def cdylib_target(package: dict[str, Any]) -> dict[str, Any] | None:
    return next((target for target in package["targets"] if "cdylib" in target["crate_types"]), None)


def run_cargo_build(context: CertoraContext, manifest: Path, settings: SorobanBuildSettings) -> None:
    features = [CERTORA_FEATURE, *(context.cargo_features or [])]
    cmd = ["cargo", "build", "--manifest-path", str(manifest), "--lib", "--target", settings.target,
           "--profile", settings.profile, "--features", " ".join(features)]
    if context.test == str(Util.TestValue.SOROBAN_BUILD_CMD):
        raise Util.TestResultsReady(cmd)

    env = with_rustflags(os.environ, [*SOROBAN_RUSTFLAGS, *settings.rustflags])
    log.info(f"Building by calling `{' '.join(cmd)}`")
    # cargo runs from the working directory on purpose: that is where rustup looks for a toolchain override and
    # where cargo starts its search for config files, exactly as for a build script invoked from there
    result = subprocess.run(cmd, env=env, capture_output=True, text=True)
    if getattr(context, 'cargo_build_verbose', False) and result.stderr:
        log.info(f"Build stderr:\n{result.stderr}")
    if result.returncode != 0:
        raise Util.CertoraUserInputError(f"`{' '.join(cmd)}` failed\n{result.stderr}")


def with_rustflags(env: Mapping[str, str], flags: list[str]) -> dict[str, str]:
    """
    The environment with flags appended to the rustflags already in force. Cargo takes CARGO_ENCODED_RUSTFLAGS over
    RUSTFLAGS, and either one over the config files, so the variable that is set is the one to extend. When neither
    is, RUSTFLAGS is set and a `build.rustflags` in a config file is shadowed, as it would be for the user's own
    RUSTFLAGS.
    """
    extended = dict(env)
    if (encoded := extended.get("CARGO_ENCODED_RUSTFLAGS")) is not None:
        extended["CARGO_ENCODED_RUSTFLAGS"] = "\x1f".join([*(encoded.split("\x1f") if encoded else []), *flags])
    else:
        extended["RUSTFLAGS"] = " ".join([*extended.get("RUSTFLAGS", "").split(), *flags])
    return extended


def profile_directory(profile: str) -> str:
    """Cargo keeps dev and test output under `debug`, release and bench under `release`, other profiles under their own name."""
    return {"dev": "debug", "test": "debug", "release": "release", "bench": "release"}.get(profile, profile)


def expected_artifact(target_directory: Path, lib_target_name: str, triple: str, profile: str, suffix: str) -> Path:
    """Where cargo uplifts a lib's final artifact; dashes in the target name become underscores in the file name."""
    return target_directory / triple / profile_directory(profile) / f"{lib_target_name.replace('-', '_')}{suffix}"


def add_solana_files_to_sources(context: CertoraContext, sources: Set[Path]) -> None:
    for attr in [Attrs.SolanaProverAttributes.SOLANA_INLINING,
                 Attrs.SolanaProverAttributes.SOLANA_SUMMARIES,
                 Attrs.SolanaProverAttributes.BUILD_SCRIPT,
                 Attrs.SolanaProverAttributes.FILES]:
        attr_name = attr.get_conf_key()
        attr_value = getattr(context, attr_name, None)
        if not attr_value:
            continue
        if isinstance(attr_value, str):
            attr_value = [attr_value]
        if not isinstance(attr_value, list):
            raise Util.CertoraUserInputError(f"{attr_value} is not a valid value for {attr_name} {attr_value}. Value "
                                             f"must be a string or a llist ")
        file_paths = [Path(s) for s in attr_value]
        for file_path in file_paths:
            if not file_path.exists():
                raise Util.CertoraUserInputError(f"in {attr_name} file {file_path} does not exist")
            sources.add(file_path.absolute().resolve())


def collect_files_from_rust_sources(context: CertoraContext, sources: Set[Path]) -> None:
    if hasattr(context, 'rust_project_directory'):
        project_directory = Path(context.rust_project_directory)

        if not project_directory.is_dir():
            raise ValueError(f"The given directory '{project_directory}' is not valid.")

        collect_declared_sources(context, project_directory, sources)
        sources.update(collect_build_inputs(context, project_directory.resolve()))

        sources.add(project_directory.absolute())
        if context.build_script:
            sources.add(Path(context.build_script).resolve())
    if getattr(context, 'conf_file', None) and Path(context.conf_file).exists():
        sources.add(Path(context.conf_file).absolute())

    add_solana_files_to_sources(context, sources)


def collect_declared_sources(context: CertoraContext, project_directory: Path, sources: Set[Path]) -> None:
    """
    The files matched by the `sources` globs the build reported (from `[package.metadata.certora]` or the build
    script's JSON), restricted to the kinds of files the report knows how to show.
    """
    patterns = ["*.rs", "*.so", "*.wasm", Util.CARGO_TOML_FILE, "Cargo.lock", "justfile"]
    exclude_dirs = [".certora_internal"]

    for source in context.rust_sources:
        for file in glob.glob(f'{project_directory.joinpath(source)}', recursive=True):
            file_path = Path(file)
            if any(excluded in file_path.parts for excluded in exclude_dirs):
                continue
            if file_path.is_file() and any(file_path.match(pattern) for pattern in patterns):
                sources.add(file_path)


# cargo and rustup look these up in the working directory and each of its ancestors
CARGO_CONFIG_FILES = [".cargo/config.toml", ".cargo/config", "rust-toolchain.toml", "rust-toolchain"]


def collect_build_inputs(context: CertoraContext, project_directory: Path) -> set[Path]:
    """
    Every local file the cargo build actually consumed, so that the uploaded sources suffice to rebuild the artifact:
    the files listed in cargo's dep-info for the artifact, what cargo needs to load the workspace at all, the
    workspace manifest and lockfile, and the cargo/rustup configuration files visible from the working directories.
    Each part degrades independently; a missing dep-info or a failing `cargo metadata` only leaves that part out,
    since the artifact may have been prebuilt or the build script may not go through cargo at all.
    """
    metadata = cargo_metadata(project_directory)
    workspace_root = Path(metadata["workspace_root"]).resolve() if metadata else project_directory
    target_directory = Path(metadata["target_directory"]).resolve() if metadata else workspace_root / "target"
    workspace_files = workspace_load_inputs(metadata) if metadata else set()

    inputs: set[Path] = {workspace_root / Util.CARGO_TOML_FILE, workspace_root / "Cargo.lock"}
    inputs.update(workspace_files)

    dep_info = find_dep_info(Path(context.files[0]).resolve(), target_directory)
    if dep_info is None:
        log.debug(f"No cargo dep-info found for {context.files[0]}; uploading only the declared sources")
    else:
        dep_files = parse_dep_info(dep_info, workspace_root)
        log.debug(f"Read {len(dep_files)} build inputs from {dep_info}")
        inputs.update(dep_files)
        # the manifests of the crates these files belong to: path dependencies of path dependencies are not in the
        # metadata, and nothing is when `cargo metadata` was unavailable
        for directory in {f.parent for f in dep_files}:
            manifest = enclosing_manifest(directory, workspace_root)
            if manifest is not None:
                inputs.add(manifest)

    manifest_dirs = {f.parent for f in workspace_files if f.name == Util.CARGO_TOML_FILE}
    start_dirs = {Path.cwd().resolve(), workspace_root, project_directory} | manifest_dirs
    inputs.update(find_toolchain_config_files(start_dirs))

    excluded_roots = [target_directory, *external_tool_roots()]

    def is_project_file(file: Path) -> bool:
        return file.is_file() and ".certora_internal" not in file.parts and \
            not any(file.is_relative_to(root) for root in excluded_roots)

    return {f for f in inputs if is_project_file(f)}


class CargoMetadataError(Exception):
    """`cargo metadata` could not be run, failed, or produced something other than a JSON object."""


def run_cargo_metadata(manifest: Path) -> dict[str, Any]:
    """
    `cargo metadata --no-deps` for the workspace containing the manifest. `--no-deps` restricts the output to the
    workspace members, which is all that is needed here, and keeps cargo from resolving the dependency graph: a full
    `cargo metadata` fetches every package in the lockfile, including ones the build never needed, so it fails
    offline on a machine that has only ever built the artifact.
    """
    cmd = ["cargo", "metadata", "--format-version", "1", "--no-deps", "--manifest-path", str(manifest)]
    try:
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=120)
    except (OSError, subprocess.TimeoutExpired) as e:
        raise CargoMetadataError(f"Could not run `{' '.join(cmd)}`: {e}") from e
    if result.returncode != 0:
        raise CargoMetadataError(f"`{' '.join(cmd)}` failed:\n{result.stderr}")
    try:
        metadata = json.loads(result.stdout)
    except json.JSONDecodeError as e:
        raise CargoMetadataError(f"Could not parse the output of `{' '.join(cmd)}`: {e}") from e
    if not isinstance(metadata, dict):
        raise CargoMetadataError(f"Unexpected output from `{' '.join(cmd)}`: a {type(metadata).__name__}")
    return metadata


def cargo_metadata(project_directory: Path) -> dict[str, Any] | None:
    """The metadata of the workspace containing project_directory, or None when it cannot be obtained."""
    manifest = project_directory / Util.CARGO_TOML_FILE
    if not manifest.is_file():
        return None
    try:
        return run_cargo_metadata(manifest)
    except CargoMetadataError as e:
        log.debug(str(e))
        return None


def workspace_load_inputs(metadata: dict[str, Any]) -> set[Path]:
    """
    The files cargo needs merely to load the workspace, whichever package is then built: every member's manifest and
    the entry file of each of its targets, and the same for every path dependency reachable from a member, inside the
    workspace or not. Cargo resolves the whole workspace before building one package, and loading a manifest checks
    that its targets' entry files exist, so a member missing its src/lib.rs fails the build even when nothing depends
    on it. The rest of such a package is never read unless it is compiled, and then the dep-info lists it.
    """
    packages_by_manifest = {Path(package["manifest_path"]).resolve(): package for package in metadata["packages"]}
    inputs: set[Path] = set()
    pending = list(packages_by_manifest)
    while pending:
        manifest = pending.pop()
        if manifest in inputs:
            continue
        inputs.add(manifest)
        package = packages_by_manifest.get(manifest)
        if package is None:
            package = external_package(manifest, packages_by_manifest)
            if package is None:
                continue
        inputs.update(Path(target["src_path"]).resolve() for target in package["targets"])
        pending.extend(Path(dependency["path"]).resolve() / Util.CARGO_TOML_FILE
                       for dependency in package["dependencies"] if dependency.get("path") is not None)
    return inputs


def external_package(manifest: Path, known: dict[Path, dict[str, Any]]) -> dict[str, Any] | None:
    """
    A path dependency outside the workspace, read through its own workspace's metadata, which is added to `known` so
    that siblings from the same place cost no second call. None when cargo cannot read it.
    """
    try:
        metadata = run_cargo_metadata(manifest)
    except CargoMetadataError as e:
        log.debug(str(e))
        return None
    for package in metadata["packages"]:
        known.setdefault(Path(package["manifest_path"]).resolve(), package)
    return known.get(manifest)


def find_dep_info(artifact: Path, target_directory: Path) -> Path | None:
    """
    Cargo writes the dep-info of an uplifted artifact next to it, with the artifact's stem and a `.d` suffix. A build
    script may report a copy of the artifact instead, so fall back to looking for that stem in the profile directories
    under the cargo target directory, taking the most recently written one.
    """
    beside = artifact.with_suffix(".d")
    if beside.is_file():
        return beside
    if not target_directory.is_dir():
        return None
    candidates = [p for pattern in [f"*/{artifact.stem}.d", f"*/*/{artifact.stem}.d"]
                  for p in target_directory.glob(pattern) if p.is_file()]
    return max(candidates, key=lambda p: cast(Path, p).stat().st_mtime, default=None)


def parse_dep_info(dep_info: Path, base_dir: Path) -> set[Path]:
    """
    Parse a cargo dep-info file. It is in Makefile syntax: `target: prerequisite prerequisite ...`, with spaces inside
    paths escaped as `\\ ` and long lines continued with a trailing backslash. Cargo emits absolute paths unless
    `build.dep-info-basedir` is configured, so relative paths are resolved against base_dir.
    """
    text = dep_info.read_text().replace("\\\n", " ")
    files: set[Path] = set()
    for line in text.splitlines():
        tokens = split_make_tokens(line)
        if tokens and tokens[0].endswith(":"):
            prerequisites = tokens[1:]
        elif len(tokens) > 1 and tokens[1] == ":":
            prerequisites = tokens[2:]
        else:
            continue
        for token in prerequisites:
            path = Path(token)
            files.add((path if path.is_absolute() else base_dir / path).resolve())
    return files


def split_make_tokens(line: str) -> list[str]:
    """
    Split a Makefile rule line on unescaped whitespace, undoing the `\\ `, `\\#`, `\\\\` and `$$` escapes.
    """
    tokens: list[str] = []
    current: list[str] = []
    i = 0
    while i < len(line):
        char = line[i]
        if char == "\\" and i + 1 < len(line) and line[i + 1] in " #\\":
            current.append(line[i + 1])
            i += 2
        elif line.startswith("$$", i):
            current.append("$")
            i += 2
        elif char.isspace():
            if current:
                tokens.append("".join(current))
                current = []
            i += 1
        else:
            current.append(char)
            i += 1
    if current:
        tokens.append("".join(current))
    return tokens


def enclosing_manifest(directory: Path, workspace_root: Path) -> Path | None:
    """
    The manifest of the crate a source directory belongs to: the nearest Cargo.toml at or above it, not looking
    further up than the workspace root.
    """
    for candidate_dir in [directory, *directory.parents]:
        manifest = candidate_dir / Util.CARGO_TOML_FILE
        if manifest.is_file():
            return manifest
        if candidate_dir == workspace_root:
            return None
    return None


def find_toolchain_config_files(start_dirs: Iterable[Path]) -> set[Path]:
    """
    cargo and rustup read their configuration from the working directory and each of its ancestors. The walk stops
    before the home directory and anything above it: configuration there is the user's rather than the project's, and
    including it would hoist the root of .certora_sources up to the home directory.
    """
    home = Path.home().resolve()
    user_level_dirs = {home, *home.parents}
    found: set[Path] = set()
    for start in start_dirs:
        for directory in [start, *start.parents]:
            if directory in user_level_dirs and directory != start:
                break
            for name in CARGO_CONFIG_FILES:
                candidate = directory / name
                if candidate.is_file():
                    found.add(candidate)
    return found


def external_tool_roots() -> list[Path]:
    """
    Where toolchains and registry/git checkouts live. Files under these are never part of the user's project.
    """
    home = Path.home()
    return [Path(os.environ.get("CARGO_HOME", home / ".cargo")).resolve(),
            Path(os.environ.get("RUSTUP_HOME", home / ".rustup")).resolve(),
            Path(os.environ.get("CERTORA_PLATFORM_TOOLS_ROOT", home / ".cache" / "solana")).resolve()]


def copy_files_to_build_dir(context: CertoraContext) -> None:
    assert context.files, "copy_files_to_build_dir: expecting files to be non-empty"
    shutil.copyfile(context.files[0], Util.get_build_dir() / Path(context.files[0]).name)

    if rust_logs := getattr(context, 'rust_logs_stdout', None):
        shutil.copy(Path(rust_logs), Util.get_build_dir() / Path(rust_logs).name)
    if rust_logs := getattr(context, 'rust_logs_stderr', None):
        shutil.copy(Path(rust_logs), Util.get_build_dir() / Path(rust_logs).name)
