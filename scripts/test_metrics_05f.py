import contextlib
import io
import json
from pathlib import Path
import runpy
import tempfile
import unittest


summarize = runpy.run_path(str(Path(__file__).with_name("metrics-05f.py")))["summarize"]


class ResultsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.output = io.StringIO()
        self.enterContext(contextlib.redirect_stdout(self.output))

    def macro(self, name, metrics, samples=None):
        path = self.folder / (name + ".json")
        path.write_text(json.dumps({"benchmarks": [
            {"name": name, "metrics": metrics, "sampledMetrics": samples or {}}
        ]}))
        summarize(path, 2)

    def test_search_requires_one_positive_span_of_each_kind(self):
        metrics = {}
        for name in ("GalleryBatch", "GalleryThumbnail"):
            metrics[name + "SumMs"] = {"runs": [100, 200]}
            metrics[name + "Count"] = {"runs": [1, 1]}
        self.macro("images", metrics)
        self.assertIn("median=150.000 p95=200.000", self.output.getvalue())
        for counts in ([1, 0], [2, 1], [1]):
            metrics["GalleryBatchCount"]["runs"] = counts
            with self.assertRaises(ValueError):
                self.macro("videos", metrics)
        with self.assertRaises(ValueError):
            self.macro("firstIndex", {"GalleryIndexSumMs": {"runs": [0]}, "GalleryIndexCount": {"runs": [1]}})

    def test_scroll_percentiles_per_iteration(self):
        self.macro("shortScroll", {}, {"frameDurationCpuMs": {"runs": [list(range(1, 101)), [5, 5]]}})
        self.assertIn("P95Ms n=2 median=50.000", self.output.getvalue())
        self.assertIn("P99Ms n=2 median=52.000", self.output.getvalue())

    def test_samples_require_warmup_and_complete_runs(self):
        path = self.folder / "samples.csv"
        data = "1,100,50,1,2\n2,200,60,3,4\n"
        path.write_text(data)
        with self.assertRaises(ValueError):
            summarize(path, 2)
        path.write_text("0,999,999,999,999\n" + data)
        summarize(path, 2)
        self.assertIn("coldMs n=2 median=150.000", self.output.getvalue())


if __name__ == "__main__":
    unittest.main()
