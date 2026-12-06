#!/usr/bin/env python3
"""Generate Rivet's bundled model-limit table from models.dev.

The app never fetches this at runtime. Run this script when refreshing the
snapshot, then commit both the script output and the updated date.

Usage:
    python3 scripts/generate_model_limits.py --source /tmp/api.json
    python3 scripts/generate_model_limits.py            # fetches models.dev

The input is the models.dev API document: provider -> models -> limit.
Models with a positive context limit are kept unless their listed output
modalities rule out text. Two kinds of row are written:

    *       <model>  <context> <output> <vision>   canonical fallback
    <key>   <model>  <context> <output> <vision>   provider-scoped entry

Canonical rows take the minimum context/output across providers, because a
model served through a smaller route must not be planned at the larger one.
"""
from __future__ import annotations

import argparse
import datetime as _dt
import json
import re
import sys
import urllib.request
from pathlib import Path
from typing import Any

SOURCE_URL = "https://models.dev/api.json"
# Provider keys we keep. Everything else still contributes to the canonical
# rows, but is not matched provider-scoped (Rivet has no way to identify it).
PROVIDER_KEYS = {
    "openai", "anthropic", "google", "google-vertex", "deepseek", "openrouter",
    "groq", "mistral", "togetherai", "fireworks-ai", "cerebras", "xai", "meta",
    "qwen", "moonshotai", "zai", "cohere", "perplexity", "ai21", "nvidia",
    "amazon-bedrock",
}
OUTPUT = Path("app/src/main/resources/model-limits.tsv")
INPUTS = ("image", "text", "audio", "video", "pdf")
Inputs = tuple[bool | None, ...]
Row = tuple[str, str, int, int | None, Inputs]


def text_model(model: dict[str, Any]) -> bool:
    modalities = model.get("modalities")
    if not isinstance(modalities, dict):
        return True
    return "text" in (modalities.get("output") or [])


def positive(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value if value > 0 else None
    return None


def model_inputs(model: dict[str, Any]) -> Inputs:
    modalities = model.get("modalities")
    if not isinstance(modalities, dict):
        return (None,) * len(INPUTS)
    inputs = modalities.get("input") or []
    return tuple(name in inputs for name in INPUTS)


# Keep this in step with ModelIdNormalizer.normalize for cloud models.
def normalized_id(raw: str) -> str:
    model = raw.strip().lower()
    model = re.sub(r":(?:free|beta|extended|thinking|online|nitro|floor|batch)$", "", model)
    if len(model) > len("-free") + 2:
        model = model.removesuffix("-free")
    prefix = "accounts/fireworks/models/"
    if model.startswith(prefix) and len(model) > len(prefix):
        model = model.removeprefix(prefix)
    owner, slash, name = model.partition("/")
    if owner and slash and name:
        model = name
    model = re.sub(r"[-_](?:19|20)\d{2}[-_]?\d{2}[-_]?\d{2}$", "", model)
    model = re.sub(r"[-_]v?(?:19|20)\d{6}$", "", model)
    return model.replace(".", "-").replace("_", "-").strip("-")


def agreed_inputs(votes: list[Inputs]) -> Inputs:
    return tuple(
        choices.pop() if len(choices) == 1 else None
        for choices in ({vote[index] for vote in votes} for index in range(len(INPUTS)))
    )


def collect(document: dict[str, Any], previous: Path | None = None) -> list[Row]:
    rows: dict[tuple[str, str], Row] = {}
    canonical: dict[str, list[tuple[int, int | None]]] = {}
    scoped_inputs: dict[tuple[str, str], Inputs] = {}
    votes: dict[str, list[Inputs]] = {}
    for provider, payload in document.items():
        models = (payload or {}).get("models") or {}
        if not isinstance(models, dict):
            continue
        for model_id, model in models.items():
            if not isinstance(model, dict):
                continue
            inputs = model_inputs(model)
            scoped_inputs[provider, model_id] = inputs
            votes.setdefault(normalized_id(model_id), []).append(inputs)
            if not text_model(model):
                continue
            limit = model.get("limit") or {}
            context = positive(limit.get("context"))
            if context is None:
                continue
            output = positive(limit.get("output"))
            canonical.setdefault(model_id, []).append((context, output))
            if provider in PROVIDER_KEYS:
                rows[provider, model_id] = (provider, model_id, context, output, inputs)
    for model_id, values in canonical.items():
        context = min(value[0] for value in values)
        outputs = [value[1] for value in values if value[1] is not None]
        output = min(outputs) if outputs else None
        rows["*", model_id] = ("*", model_id, context, output, agreed_inputs(votes[normalized_id(model_id)]))
    if previous:
        for line in previous.read_text().splitlines():
            if not line or line.startswith("#"):
                continue
            provider, model_id, context, output, *old_inputs = line.split("\t")
            inputs = (
                agreed_inputs(votes.get(normalized_id(model_id), [])) if provider == "*"
                else scoped_inputs.get((provider, model_id), (None,) * len(INPUTS))
            )
            old_image = {"1": True, "0": False}.get(old_inputs[0]) if old_inputs else None
            rows[provider, model_id] = (
                provider, model_id, int(context), int(output) if output else None, (old_image, *inputs[1:]),
            )
    return sorted(rows.values(), key=lambda row: (row[0] != "*", row[0], row[1].lower(), row[1]))


def render(rows: list[Row], generated: str) -> str:
    lines = [
        "# Rivet model-limit snapshot. Generated by scripts/generate_model_limits.py.",
        f"# source: {SOURCE_URL}",
        f"# generated: {generated}",
        "# licence: MIT (models.dev); see licenses/models.dev-MIT.txt",
        "# provider\tmodel\tcontext\toutput\timage\ttext\taudio\tvideo\tpdf",
    ]
    for provider, model_id, context, output, inputs in rows:
        fields = [provider, model_id, str(context), "" if output is None else str(output)]
        extra = ["\t" + ("" if support is None else str(int(support))) for support in inputs]
        lines.append("\t".join(fields) + "".join(extra).rstrip("\t"))
    return "\n".join(lines) + "\n"


def load(source: str | None) -> dict[str, Any]:
    if source:
        return json.loads(Path(source).read_text())
    with urllib.request.urlopen(SOURCE_URL, timeout=120) as response:
        return json.loads(response.read())


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", help="local models.dev api.json")
    parser.add_argument("--preserve-limits", type=Path, help="keep the token limits from an existing TSV")
    parser.add_argument("--output", default=str(OUTPUT))
    parser.add_argument("--generated", default=_dt.date.today().isoformat())
    args = parser.parse_args(argv)
    rows = collect(load(args.source), args.preserve_limits)
    target = Path(args.output)
    target.write_text(render(rows, args.generated))
    print(f"wrote {len(rows)} rows to {target}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
