import unittest

from traces import CLIENT, SERVER, count, services, trace


class TracesTest(unittest.TestCase):
    def test_server_span_continues_the_client_span(self):
        client, server = (
            r["scopeSpans"][0]["spans"][0] for r in trace("ab" * 16, 10**18)["resourceSpans"]
        )
        self.assertEqual(server["parentSpanId"], client["spanId"])
        self.assertEqual((client["traceId"], server["traceId"]), ("ab" * 16, "ab" * 16))
        self.assertEqual((client["kind"], server["kind"]), (3, 2))

    def test_services_of_a_found_trace(self):
        self.assertEqual(services({"trace": trace("ab" * 16, 10**18)}), {CLIENT, SERVER})

    def test_trace_not_found_yet(self):
        self.assertEqual(services({}), set())

    def test_count_without_a_series(self):
        self.assertEqual(count({"data": {"result": []}}), 0)

    def test_count(self):
        self.assertEqual(count({"data": {"result": [{"value": [1, "3"]}]}}), 3)


if __name__ == "__main__":
    unittest.main()
