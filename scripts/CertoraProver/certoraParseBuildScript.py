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

import subprocess
import json
import logging
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from CertoraProver.certoraContextClass import CertoraContext
from Shared import certoraUtils as Util
from CertoraProver.certoraCollectRunMetadata import RunMetaData
from CertoraProver.certoraCollectConfigurationLayout import collect_configuration_layout

build_script_logger = logging.getLogger("build_script")


@dataclass(frozen=True)
class BuildLogs:
    """Files holding the build's captured output, as reported by a build script."""
    stdout: "str | None"
    stderr: "str | None"


@dataclass(frozen=True)
class RustBuild:
    """
    What a Rust build hands back to the prover, however it was produced: by a build script, by `cargo certora-sbf`,
    or by cargo driven from the package's metadata. Paths are kept as reported, relative ones included, since the
    source tree is built relative to the working directory.
    """
    project_directory: Path
    sources: list[str]
    executable: Path
    logs: "BuildLogs | None" = None
    solana_inlining: list[str] = field(default_factory=list)
    solana_summaries: list[str] = field(default_factory=list)


def update_metadata(context: CertoraContext, attr_name: str) -> None:
    metadata = RunMetaData.load_file()
    metadata['conf'][attr_name] = getattr(context, attr_name)
    RunMetaData.dump_file(metadata)

    configuration_layout = collect_configuration_layout()
    configuration_layout.dump()


def declared_files(json_obj: dict, key: str) -> list[str]:
    """The relative paths a build script listed under `key`, accepting a single string for a one-element list."""
    values = json_obj.get(key)
    if isinstance(values, str):
        values = [values] if values else []
    if not isinstance(values, list):
        return []
    for value in values:
        assert isinstance(value, str), f"expected a string in '{key}', got {value} of type {type(value).__name__}"
        if os.path.isabs(value):
            raise Util.CertoraUserInputError(f"Invalid path in '{key}': {value} must be relative")
    return values


def add_solana_files_to_context(context: CertoraContext, build: RustBuild) -> None:
    """Inlining and summary files the build reported, unless the conf already names them."""
    for attr_name, values in [(Util.SOLANA_INLINING, build.solana_inlining),
                              (Util.SOLANA_SUMMARIES, build.solana_summaries)]:
        if getattr(context, attr_name, None) or not values:
            continue
        cwd = os.getcwd()
        setattr(context, attr_name, [os.path.relpath(build.project_directory / value, cwd) for value in values])
        update_metadata(context, attr_name)


def apply_build_result(context: CertoraContext, build: RustBuild) -> None:
    context.rust_project_directory = str(build.project_directory)
    context.rust_sources = build.sources
    if build.logs is not None:
        context.rust_logs_stdout = build.logs.stdout
        context.rust_logs_stderr = build.logs.stderr

    assert not context.files, f"apply_build_result: expecting files to be empty, got: {context.files}"
    context.files = [str(build.executable)]

    add_solana_files_to_context(context, build)


def parse_build_script_output(build_script: str, stdout: str) -> RustBuild:
    json_obj: Any = json.loads(stdout)

    if not json_obj:
        raise Util.CertoraUserInputError(f"No JSON output from build script {build_script}")

    if missing_keys := [key for key in ["success", "project_directory", "sources", "executables"] if key not in json_obj]:
        raise Util.CertoraUserInputError(f"Missing required keys in build script response: {', '.join(missing_keys)}")

    if not json_obj.get("success"):
        raise Util.CertoraUserInputError(
            f"Compilation failed using build script: {build_script}\n"
            f"Success value in JSON response is False."
        )

    project_directory = Path(json_obj["project_directory"])
    log = json_obj.get("log")
    return RustBuild(
        project_directory=project_directory,
        sources=json_obj["sources"],
        executable=project_directory / json_obj["executables"],
        logs=BuildLogs(stdout=log.get('stdout'), stderr=log.get('stderr')) if log is not None else None,
        solana_inlining=declared_files(json_obj, Util.SOLANA_INLINING),
        solana_summaries=declared_files(json_obj, Util.SOLANA_SUMMARIES),
    )


def run_rust_build(context: CertoraContext, build_cmd: list[str]) -> None:
    """Run a build script, or `cargo certora-sbf`, and take the build it describes in its JSON output."""
    try:
        build_script_logger.info(f"Building by calling `{' '.join(build_cmd)}`")
        result = subprocess.run(build_cmd, capture_output=True, text=True)

        if getattr(context, 'cargo_build_verbose', False) and result.stderr:
            build_script_logger.info(f"Build stderr:\n{result.stderr}")

        # Check if the script executed successfully
        if result.returncode != 0:
            raise Util.CertoraUserInputError(f"Error running the script {context.build_script}\n{result.stderr}")

        build = parse_build_script_output(context.build_script, result.stdout)
    except Util.CertoraUserInputError:
        raise
    except FileNotFoundError as e:
        raise Util.CertoraUserInputError(f"File not found: {e}")
    except json.JSONDecodeError as e:
        raise Util.CertoraUserInputError(f"Error decoding JSON: {e}")
    except Exception as e:
        raise Util.CertoraUserInputError(f"An unexpected error occurred: {e}")

    apply_build_result(context, build)

    if context.test == str(Util.TestValue.AFTER_BUILD_RUST):
        raise Util.TestResultsReady(context)
