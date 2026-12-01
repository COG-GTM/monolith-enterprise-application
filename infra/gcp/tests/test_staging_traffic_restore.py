import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


class StagingTrafficRestoreTest(unittest.TestCase):
    def test_runbook_restores_the_saved_traffic_array_in_one_patch(self):
        root = Path(__file__).resolve().parents[1]
        readme = (root / "README.md").read_text()
        blocks = re.findall(r"^ *```bash\n(.*?)^ *```", readme, re.MULTILINE | re.DOTALL)
        restore = next(block for block in blocks if "TRAFFIC_BODY=" in block)
        traffic = [
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-a", "percent": 35},
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-b", "percent": 25, "tag": "beta"},
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_LATEST", "percent": 40, "tag": "latest"},
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-c", "tag": "preview"},
        ]
        setup = """
set -euo pipefail
STAGING_SERVICE_API=https://run.googleapis.com/v2/projects/snowman-test/locations/us-central1/services/snowman
staging_run_api() {
  [[ "$#" == 5 && "$1" == --request && "$2" == PATCH && "$3" == --json &&
     "$5" == "$STAGING_SERVICE_API?updateMask=traffic" ]]
  printf '%s\\n' "$4"
}
"""
        cases = {
            "mixed tagged and untagged shares": traffic,
            "100 percent named pin": [
                {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-a", "percent": 100},
            ],
            "implicit latest": [],
        }
        for scenario, expected in cases.items():
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as directory:
                record = Path(directory) / "staging-traffic.json"
                record.write_text(json.dumps(expected))
                result = subprocess.run(
                    ["bash", "-c", setup + restore], cwd=root, text=True, capture_output=True,
                    env={**os.environ, "STAGING_TRAFFIC_RECORD": str(record)}, check=False,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(json.loads(result.stdout), {"traffic": expected})
        self.assertLess(readme.index("TRAFFIC_BODY="), readme.index("Resume staging CI and writers"))
