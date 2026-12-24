import unittest

from fraud_retry import problems

DELAYED = [("REJECTED", 0.2), ("REJECTED", 1.9)]
QUICK = [("REJECTED", 0.2), ("REJECTED", 0.4)]


class ProblemsTest(unittest.TestCase):
    def test_retry_hides_the_broken_pod(self):
        self.assertEqual(problems(DELAYED, QUICK), [])

    def test_broken_pod_that_got_no_traffic_proves_nothing(self):
        self.assertIn("bozuk pod'a çağrı gitmemiş", problems(QUICK, QUICK)[0])

    def test_failed_transfer(self):
        found = problems(DELAYED, [("FAILED", 0.3), ("REJECTED", 0.2)])
        self.assertEqual(found, ["retry açıkken 1 havale fraud'dan cevap alamadı"])

    def test_transfer_saved_by_temporal_instead_of_the_mesh(self):
        found = problems(DELAYED, DELAYED)
        self.assertEqual(found, ["retry açıkken 1 havaleyi yine Temporal denedi"])


if __name__ == "__main__":
    unittest.main()
