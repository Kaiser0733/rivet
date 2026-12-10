import unittest

from generate_model_prices import build, model_bands, router_bands, render


class CatalogPricesTest(unittest.TestCase):
    def test_openrouter_per_token_to_usd_per_million(self):
        c = {"prompt": ".00000002", "completion": ".0000002", "input_cache_read": ".000000001"}
        rows = build("", {}, {"data": [
            {"id": "sample:free", "context_length": 100000, "top_provider": {"context_length": 32000},
             "architecture": {"output_modalities": ["text"]}, "pricing": c}
        ]}, {"inference": []})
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
        rows = build("openai\tm\t8000\t2000\n*\tfake\t1024\t128\n", catalog, {"data": []}, {"inference": []})
        self.assertIn(("openai", "m"), rows)
        self.assertNotIn(("*", "fake"), rows)


    def test_river_uses_only_per_token_inference_prices(self):
        rates = {"model": "GLM-5.3", "input": 1.12, "cached_input": .13, "output": 3.52}
        feed = {"inference": [rates], "training_and_sampling": [dict(rates, model="moonshotai/Kimi-K3")]}
        rows = build("", {}, {"data": []}, feed)
        self.assertIn("river\tGLM-5.3\t1048576\t0:1.12:3.52:0.13:1.12", render(rows, [], "test"))
        self.assertEqual((1048576, []), rows["river", "moonshotai/Kimi-K3"])
        self.assertEqual((1048576, []), rows["sarvam", "glm5.3"])

    def test_only_confirmed_free_routes_get_a_zero_price(self):
        ids = [("zai", "glm-4.7-flash"), ("zai", "unverified"), ("nvidia", "glm-4.7-flash")]
        limits = "\n".join(f"{p}\t{m}\t8000" for p, m in ids)
        rows = build(limits, {}, {"data": []}, {"inference": []})
        self.assertEqual([(0, [0, 0, 0, 0])], rows[ids[0]][1])
        self.assertEqual([], rows[ids[1]][1])
        self.assertEqual([], rows[ids[2]][1])
