"""Generate the host coverage table from the protocol ABI and Kotlin dispatch."""
import argparse
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1] / "src/main"


def abi(path):
    result = {}
    for module in json.loads(path.read_text())["modules"]:
        for f in module["functions"]:
            key = (module["export"], f["export"])
            if key in result:
                raise ValueError(f"duplicate export: {key}")
            result[key] = (module["name"], f["name"], [a["type"] for a in f["args"]], f["return"])
    return result


def category(module, name, ret):
    path = ROOT / f"kotlin/wasm/host/soroban/modules/{module.capitalize()}ModuleImpl.kt"
    code = re.sub(r"//.*", "", path.read_text())
    arm = re.search(rf'"{name}"(?:,\s*"\w+")*\s*->\s*(\S+)', code)
    if not arm or arm[1] == "null":
        return "no-op" if ret == "Void" else "unconstrained"
    if name in {"log_from_linear_memory", "dummy0", "protocol_gated_dummy"}:
        return "no-op"
    if name in {"call", "try_call"}:
        return "request trace; unconstrained return"
    if name in {"contract_event", "update_current_contract_wasm", "require_auth", "require_auth_for_args"}:
        return "request trace"
    if name == "vec_first_index_of":
        return "checked bound"
    if name == "obj_cmp":
        return "integer and symbol order; digest equality otherwise"
    if name.startswith(("obj_from_", "obj_to_")) or name in {
        "vec_len", "vec_get", "map_len", "get_current_contract_address", "fail_with_error"
    }:
        return "precise on well-typed modeled inputs"
    # A dispatch arm alone does not certify every path of a host function.
    return "partial model"


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("protocol", type=Path, help="soroban-env-common 30.0.1 env.json")
args = parser.parse_args()
model = abi(ROOT / "resources/soroban/env.json")
protocol = abi(args.protocol)
if len(protocol) != 202:
    raise ValueError("expected the 202 protocol 30.0.1 functions")
print("import\tfunction\tcoverage")
for key, (module, name, params, ret) in sorted(protocol.items()):
    status = "unsupported"
    if key in model:
        if model[key] != protocol[key]:
            raise ValueError(f"signature mismatch at {key}: {model[key]} vs {protocol[key]}")
        status = category(module, name, ret)
    print(f"{key[0]}.{key[1]}\t{name}\t{status}")
