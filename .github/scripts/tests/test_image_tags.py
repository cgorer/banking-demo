import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parents[1]))

from image_tags import image_tags


class ImageTagsTest(unittest.TestCase):
    def test_release_candidate_never_moves_latest(self):
        self.assertEqual(image_tags("v1.0.0-rc.1", "abc", ["v1.0.0-rc.1"]), ["abc", "v1.0.0-rc.1"])
        self.assertNotIn("latest", image_tags("v1.1.0-rc.1", "abc", ["v1.0.0", "v1.1.0-rc.1"]))

    def test_newest_stable_release_moves_latest(self):
        released = ["v1.9.0", "v1.10.0", "v1.11.0-rc.1"]
        self.assertEqual(image_tags("v1.10.0", "abc", released), ["abc", "v1.10.0", "latest"])

    def test_rerun_of_an_older_release_leaves_latest(self):
        self.assertNotIn("latest", image_tags("v1.9.0", "abc", ["v1.9.0", "v1.10.0"]))


if __name__ == "__main__":
    unittest.main()
