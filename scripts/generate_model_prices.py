#!/usr/bin/env python3
"""Build the offline footer catalogue. No provider requests are made by the app."""
import argparse
import hashlib
import json
from decimal import Decimal
from pathlib import Path

MODELS = "https://models.dev/api.json"
ROUTER = "https://openrouter.ai/api/v1/models"
RIVER = "https://docs.river.ai/guides/inference-models/"
RIVER_PRICES = "https://console.river.ai/api/public/pricing"
ZAI_PRICES = "https://docs.z.ai/guides/overview/pricing"
SARVAM = "https://docs.sarvam.ai/api/token-factory/models"
ZAI_FREE = {"glm-4.5-flash", "glm-4.6v-flash", "glm-4.7-flash"}
RIVER_WINDOWS = {
    "GLM-5.3": 1048576, "zai-org/GLM-5.3-Flash": 1048576,
    "deepseek-ai/DeepSeek-V4.1-Flash-1017": 1048576, "deepseek-ai/DeepSeek-V4.1-Flash": 1048576,
    "moonshotai/Kimi-K3": 1048576, "moonshotai/Kimi-K3.1-Pro": 1048576,
    "nvidia/NVIDIA-Nemotron-3.5-Super-VL-120B-A12B-NVFP4": 1048576, "Qwen/Qwen3.8-27B-FP8": 262144,
}
SARVAM_WINDOWS = {
    "deepseekv4.1-flash-1017": 1048576, "deepseekv4.1-flash-1017-interactive": 1048576,
    "glm5.3": 1048576, "glm5.3-flash": 1048576, "kimi-k3.1-pro": 1048576, "deepseekv4-pro": 1048576,
    "gemma4": 262144, "qwen38-27b": 262144, "sarvam-105b": 128000, "sarvam-105b-conversations": 32000,
}
SCOPES = set("openai anthropic google openrouter deepseek groq mistral togetherai fireworks-ai "
             "cerebras xai moonshotai zai cohere perplexity ai21 nvidia".split())


def number(value):
    if value is None:
        return None
    value = Decimal(str(value))
    return value if value.is_finite() and value >= 0 else None


def costs(c, fields, multiplier=1):
    values = [number(c.get(k)) for k in fields]
    if any(v is None for v in values[:2]):
        return None
    i, o, read, write = values
    return [v * multiplier for v in (i, o, i if read is None else read, i if write is None else write)]


def model_bands(provider, model):
    c = model.get("cost", {})
    fields = ("input", "output", "cache_read", "cache_write")
    # DeepSeek varies by hour and public holiday; NIM lists developer credits, not USD.
    if provider in {"deepseek", "nvidia"} or not (base := costs(c, fields)):
        return []
    if not any(base) or c.get("reasoning", c["output"]) != c["output"]:
        return []
    tiers = c.get("tiers", [])
    if c.get("context_over_200k") and not tiers:
        return []
    bands = [(0, base)]
    for tier in tiers:
        threshold = tier.get("tier", {})
        if threshold.get("type") != "context" or not isinstance(threshold.get("size"), int):
            return []
        bands.append((threshold["size"] + 1, costs(c | tier, fields)))
    return bands


def router_bands(c):
    fields = ("prompt", "completion", "input_cache_read", "input_cache_write")
    base = costs(c, fields, 1_000_000)
    if base is None or number(c.get("request", 0)) != 0:
        return []
    bands = [(0, base)]
    for tier in c.get("overrides", []):
        if set(tier) - {*fields, "min_prompt_tokens"} or not isinstance(tier.get("min_prompt_tokens"), int):
            return []
        bands.append((tier["min_prompt_tokens"], costs(c | tier, fields, 1_000_000)))
    return bands


def build(limits, models, router, river):
    rows = {}
    for line in limits.splitlines():
        if line.startswith("#") or not line:
            continue
        scope, model, window, *_ = line.split("\t")
        if scope not in SCOPES:
            continue
        entry = models.get(scope, {}).get("models", {}).get(model, {})
        bands = [] if scope == "openrouter" else model_bands(scope, entry)
        if scope == "zai" and model in ZAI_FREE and not bands:
            bands = [(0, [Decimal(0)] * 4)]
        rows[scope, model] = int(window), bands
    for model in router["data"]:
        if "text" not in model["architecture"]["output_modalities"]:
            continue
        window = model.get("context_length")
        if not window or window <= 0:
            continue
        # Respect an upstream route with a lower limit than the model-level listing.
        route = (model.get("top_provider") or {}).get("context_length")
        if route and route > 0:
            window = min(window, route)
        rows["openrouter", model["id"]] = window, router_bands(model["pricing"])
    inference = {r["model"]: r for r in river["inference"]}
    for model, window in RIVER_WINDOWS.items():
        rates = costs(inference.get(model, {}), ("input", "output", "cached_input", "input"))
        rows["river", model] = window, [(0, rates)] if rates else []
    for model, window in SARVAM_WINDOWS.items():
        rows["sarvam", model] = window, []  # Published prices are in INR, not USD.
    return rows


def render(rows, sources, date):
    lines = [f"# Published token windows and USD list rates per million; {date}.",
             "# Direct routes: models.dev (MIT, licenses/models.dev-MIT.txt) and the checked-in model-limits.tsv.",
             *(f"# {url} sha256={hashlib.sha256(blob).hexdigest()}" for url, blob in sources),
             f"# Direct model guides: {RIVER} {SARVAM} {ZAI_PRICES}",
             "# provider\tmodel\twindow\tmin_prompt:input:output:cache_read:cache_write ..."]
    for (scope, model), (window, bands) in sorted(rows.items()):
        encoded = [":".join([str(threshold), *(format(n.normalize(), "f") for n in rates)])
                   for threshold, rates in sorted(bands)]
        lines.append("\t".join([scope, model, str(window), *encoded]))
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--models", type=Path, required=True, help=MODELS)
    parser.add_argument("--openrouter", type=Path, required=True, help=ROUTER)
    parser.add_argument("--river", type=Path, required=True, help=RIVER_PRICES)
    parser.add_argument("--date", required=True)
    parser.add_argument("--limits", type=Path, default=Path("app/src/main/resources/model-limits.tsv"))
    parser.add_argument("--output", type=Path, default=Path("app/src/main/resources/model-prices.tsv"))
    args = parser.parse_args()
    sources = [(MODELS, args.models.read_bytes()), (ROUTER, args.openrouter.read_bytes()),
               (RIVER_PRICES, args.river.read_bytes())]
    rows = build(args.limits.read_text(), *(json.loads(blob) for _, blob in sources))
    args.output.write_text(render(rows, sources, args.date))
