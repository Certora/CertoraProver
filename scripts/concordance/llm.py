#      The Certora Prover
#      Copyright (C) 2025  Certora Ltd.
#
#      This program is free software: you can redistribute it and/or modify
#      it under the terms of the GNU General Public License as published by
#      the Free Software Foundation, version 3 of the License.
#
#      This program is distributed in the hope that it will be useful,
#      but WITHOUT ANY WARRANTY; without even the implied warranty of
#      MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
#      GNU General Public License for more details.
#
#      You should have received a copy of the GNU General Public License
#      along with this program.  If not, see <https://www.gnu.org/licenses/>.

"""Construction of the Anthropic chat models driving the harness and rewrite workflows."""

from dataclasses import dataclass
from typing import Any, Literal, get_args

from langchain_anthropic import ChatAnthropic

ModelFamily = Literal["opus", "sonnet", "haiku", "fable", "mythos"]
_MODEL_FAMILIES: tuple[str, ...] = get_args(ModelFamily)

# The last version to take a fixed thinking budget; later models think adaptively.
_LAST_BUDGETED_THINKING_VERSION = (4, 5)

# The last version to return a thinking summary unasked; later models leave the thinking text
# empty unless the request opts in.
_LAST_DEFAULT_SUMMARY_VERSION = (4, 6)


@dataclass(frozen=True)
class ModelSettings:
    """
    The command line's choices for one model. `thinking_tokens` is the thinking budget for models
    that predate adaptive thinking.
    """
    model: str
    max_tokens: int
    thinking_tokens: int


@dataclass(frozen=True)
class AdaptiveThinking:
    request_summary: bool


@dataclass(frozen=True)
class BudgetedThinking:
    budget_tokens: int


ThinkingMode = AdaptiveThinking | BudgetedThinking


def _model_version(model: str) -> tuple[int, int]:
    """The (major, minor) version of a `claude-<family>-<major>[-<minor>]` model identifier."""
    parts = model.split("-")
    if len(parts) < 3 or parts[0] != "claude" or parts[1] not in _MODEL_FAMILIES:
        raise ValueError(f"Unrecognized model identifier {model}; expected claude-<family>-<major>[-<minor>]")
    try:
        major = int(parts[2])
        minor = int(parts[3]) if len(parts) > 3 else 0
    except ValueError as exc:
        raise ValueError(f"Ill-formed version in model identifier {model}") from exc
    return (major, minor)


def _thinking_mode(settings: ModelSettings) -> ThinkingMode:
    version = _model_version(settings.model)
    if version <= _LAST_BUDGETED_THINKING_VERSION:
        return BudgetedThinking(budget_tokens=settings.thinking_tokens)
    return AdaptiveThinking(request_summary=version > _LAST_DEFAULT_SUMMARY_VERSION)


def build_chat_model(settings: ModelSettings) -> ChatAnthropic:
    thinking: dict[str, Any]
    match _thinking_mode(settings):
        case AdaptiveThinking(request_summary=request_summary):
            thinking = {"type": "adaptive"}
            if request_summary:
                # Billed the same either way; the summary is there for debugging.
                thinking["display"] = "summarized"
        case BudgetedThinking(budget_tokens=budget_tokens):
            thinking = {"type": "enabled", "budget_tokens": budget_tokens}

    return ChatAnthropic(
        model_name=settings.model,
        max_tokens_to_sample=settings.max_tokens,
        # For a streamed response this bounds the silence between chunks, so a connection that
        # dies mid-stream fails (and is retried) instead of hanging the run.
        timeout=300.0,
        # A long turn with thinking can outlast the SDK's ceiling for non-streaming requests.
        streaming=True,
        max_retries=8,
        stop=None,
        thinking=thinking,
    )
