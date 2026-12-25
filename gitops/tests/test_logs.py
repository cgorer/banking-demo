import unittest

from logs import linked_trace, unexpected_labels

TRACE = "4bf92f3577b34da6a3ce929d0e0e4736"
LOKI = {
    "jsonData": {
        "derivedFields": [{"datasourceUid": "tempo", "matcherRegex": r"\[([0-9a-f]{32})-"}]
    }
}


class LogsTest(unittest.TestCase):
    def test_line_with_a_trace_is_linked(self):
        self.assertEqual(linked_trace(LOKI, f"INFO [{TRACE}-00f067aa0ba902b7] x"), TRACE)

    def test_line_without_a_trace(self):
        self.assertIsNone(linked_trace(LOKI, "INFO [-] x"))

    def test_link_to_another_data_source_does_not_count(self):
        other = {"jsonData": {"derivedFields": [{"datasourceUid": "x", "matcherRegex": "(.*)"}]}}
        self.assertIsNone(linked_trace(other, TRACE))

    def test_trace_id_as_a_label_is_reported(self):
        self.assertEqual(unexpected_labels(["namespace", "pod", "trace_id"]), {"trace_id"})

    def test_labels_added_by_loki_do_not_count(self):
        self.assertEqual(unexpected_labels(["namespace", "__stream_shard__"]), set())


if __name__ == "__main__":
    unittest.main()
