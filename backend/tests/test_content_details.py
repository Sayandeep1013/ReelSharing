import unittest

from services.content_details import evidence_records, media_duration, normalize_category, normalize_details


class ContentDetailsTest(unittest.TestCase):
    def test_recipe_filters_unknown_fields_and_keeps_order(self):
        result = normalize_details({"type": "recipe", "fields": {
            "steps": [
                {"text": "Mix", "timestamp_seconds": 4},
                {"text": "Bake", "timestamp_seconds": 9},
                {"text": " mix ", "timestamp_seconds": 9},
                {"text": "Serve", "timestamp_seconds": 40},
            ],
            "unrecognized": [{"text": "unrecognized", "timestamp_seconds": 4}],
        }}, [(4, "mix"), (9, "bake"), (40, "serve")], duration=20)
        self.assertEqual(list(result["fields"]), ["steps"])
        self.assertEqual(result["fields"]["steps"], [
            {"text": "Mix", "timestamp_seconds": 4},
            {"text": "Bake", "timestamp_seconds": 9},
            {"text": "Serve", "timestamp_seconds": None},
        ])
        self.assertEqual(normalize_category("Other", result), "Cooking")

    def test_massage_omits_unknown_video_positions(self):
        result = normalize_details({"type": "massage", "fields": {
            "techniques": [{"text": "Roll the hand", "timestamp_seconds": 21}],
            "cautions": [{"text": " ", "timestamp_seconds": 1}],
        }}, [(1, "Roll the hand")])
        self.assertEqual(result["fields"], {"techniques": [{"text": "Roll the hand", "timestamp_seconds": None}]})
        self.assertEqual(normalize_category("Fitness", result), "Health")

    def test_gaming_type_and_category(self):
        result = normalize_details({"type": "gaming", "fields": {
            "game": [{"text": "Valorant", "timestamp_seconds": 0}],
        }}, [(0, "Valorant")])
        self.assertEqual(result["version"], 1)
        self.assertEqual(normalize_category("Entertainment", result), "Gaming")

    def test_sparse_and_malformed_outputs(self):
        self.assertIsNone(normalize_details({"type": "recipe", "fields": {"steps": [{"text": "Invented"}]}}, []))
        self.assertIsNone(normalize_details({"type": ["recipe"], "fields": {}}, [(3, "Mix")]))
        self.assertIsNone(normalize_details({"type": "recipe", "fields": {"steps": [None, "bad"]}}, [(3, "Mix")]))
        self.assertEqual(normalize_category("Unknown", None), "Other")
        self.assertEqual(normalize_category("Design", None), "Design")

    def test_duration_and_evidence(self):
        self.assertIsNone(media_duration({"duration": None}))
        self.assertIsNone(media_duration({"duration": float("inf")}))
        self.assertIsNone(media_duration({"duration": True}))
        self.assertEqual(media_duration({"duration": 42.8}), 42)
        rows = [None, {"text": "Test", "start": 3.7}, {"text": " ", "start": 20}]
        self.assertEqual(evidence_records(rows, "start", "text", 10, 25), [(3, "Test")])
