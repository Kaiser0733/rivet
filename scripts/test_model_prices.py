import unittest

from generate_model_prices import build, model_bands, router_bands, render


class CatalogPricesTest(unittest.TestCase):
    def test_openrouter_per_token_to_usd_per_million(self):
        c = {"prompt": ".00000002", "completion": ".0000002", "input_cache_read": ".000000001"}
        rows = build("", {}, {"data": [
            {"id": "sample:free", "context_length": 100000, "top_provider": {"context_length": 32000},
             "architecture": {"output_modalities": ["text"]}, "pricing": c}
        ]})
        self.assertIn("openrouter\tsample:free\t32000\t0:0.02:0.2:0.001:0.02\n", render(rows, [], "test"))

    def test_time_varying_or_missing_usd_rates_are_not_flat_rates(self):
        self.assertEqual([], router_bands({"prompt": ".1", "completion": ".2", "overrides": [{"utc_start": 1500}]}))
        self.assertEqual([], router_bands({"prompt": "0"}))
        self.assertEqual([], router_bands({"prompt": "-1", "completion": "-1"}))
        self.assertEqual([], model_bands("deepseek", {"cost": {"input": .15, "output": .6}}))
        self.assertEqual([], model_bands("nvidia", {"cost": {"input": 0, "output": 0}}))

    def test_free_price_is_different_from_no_price(self):
        bands = router_bands({"prompt": "0", "completion": "0"})
        self.assertEqual([(0, [0, 0, 0, 0])], bands)

    def test_provider_and_model_id_must_both_be_in_the_snapshot(self):
        catalog = {"openai": {"models": {"m": {"cost": {"input": 1, "output": 2}}}}}
        rows = build("openai\tm\t8000\t2000\n*\tfake\t1024\t128\n", catalog, {"data": []})
        self.assertIn(("openai", "m"), rows)
        self.assertNotIn(("*", "fake"), rows)
