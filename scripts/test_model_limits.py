import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_model_limits as gen


class GenerateModelLimitsTest(unittest.TestCase):
    def document(self):
        return {
            "openai": {
                "models": {
                    "gpt-4o": {
                        "modalities": {"output": ["text"]},
                        "limit": {"context": 128000, "output": 16384},
                    },
                    "image-only": {
                        "modalities": {"output": ["image"]},
                        "limit": {"context": 4096, "output": 1024},
                    },
                    "no-context": {
                        "modalities": {"output": ["text"]},
                        "limit": {"output": 1024},
                    },
                },
            },
            "small-route": {
                "models": {
                    "gpt-4o": {
                        "modalities": {"output": ["text"]},
                        "limit": {"context": 64000, "output": 8000},
                    },
                    "tiny": {
                        "modalities": {"output": ["text"]},
                        "limit": {"context": 8192},
                    },
                },
            },
        }

    def test_collect_keeps_text_models_and_minimum_canonical_limits(self):
        rows = gen.collect(self.document())
        canonical = {(provider, model): (context, output) for provider, model, context, output, _ in rows}
        self.assertEqual((64000, 8000), canonical[("*", "gpt-4o")])
        self.assertEqual((8192, None), canonical[("*", "tiny")])
        self.assertEqual((128000, 16384), canonical[("openai", "gpt-4o")])
        self.assertNotIn(("openai", "image-only"), canonical)
        self.assertNotIn(("openai", "no-context"), canonical)
        self.assertEqual(["gpt-4o", "tiny"], [model for provider, model, *_ in rows if provider == "*"])

    def test_render_is_deterministic_and_names_its_source(self):
        rows = gen.collect(self.document())
        text = gen.render(rows, "2026-11-25")
        self.assertIn("# generated: 2026-11-25", text)
        self.assertIn("# licence: MIT", text)
        self.assertEqual(text, gen.render(rows, "2026-11-25"))
        self.assertTrue(text.endswith("\n"))

    def test_render_keeps_scoped_inputs_and_omits_only_disputed_canonical_inputs(self):
        source = self.document()
        source["openai"]["models"]["gpt-4o"]["modalities"]["input"] = ["text", "image", "pdf"]
        routes = source["small-route"]["models"]
        dated = routes.pop("gpt-4o")
        dated["modalities"]["input"] = ["text", "audio", "pdf"]
        routes["lab/gpt-4o-2026-01-01"] = dated
        routes["legacy"] = {"limit": {"context": 2048, "output": 512}}
        text = gen.render(gen.collect(source), "2026-12-05")
        self.assertIn("openai\tgpt-4o\t128000\t16384\t1\t1\t0\t0\t1\n", text)
        self.assertIn("*\tgpt-4o\t128000\t16384\t\t1\t\t0\t1\n", text)
        self.assertIn("*\tlab/gpt-4o-2026-01-01\t64000\t8000\t\t1\t\t0\t1\n", text)
        self.assertIn("*\ttiny\t8192\t\t0\t0\t0\t0\t0\n", text)
        self.assertIn("*\tlegacy\t2048\t512\n", text)

    def test_positive_rejects_zero_and_bool(self):
        self.assertIsNone(gen.positive(0))
        self.assertIsNone(gen.positive(-1))
        self.assertIsNone(gen.positive(True))
        self.assertEqual(5, gen.positive(5))


if __name__ == "__main__":
    unittest.main()
