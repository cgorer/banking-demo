import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).parents[1]
sys.path.insert(0, str(SCRIPTS))

from coverage_table import read, table  # noqa: E402

HEADER = (
    "GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,"
    "LINE_MISSED,LINE_COVERED,COMPLEXITY_MISSED,COMPLEXITY_COVERED,METHOD_MISSED,METHOD_COVERED\n"
)


def counts(line, branch):
    """Yüzde 100 üzerinden; ör. counts(97.1, 87.4)."""
    return {"line": (round(line * 10), 1000), "branch": (round(branch * 10), 1000)}


class TableTest(unittest.TestCase):
    """SPEC 20.4'teki tablo."""

    def rows(self, text):
        return [line for line in text.splitlines() if line.startswith("| ")][1:]

    def test_shows_increase_decrease_and_no_change(self):
        current = {"account": counts(97.1, 87.4), "transfer": counts(95.9, 94.0)}
        main = {"account": counts(96.7, 87.4), "transfer": counts(97.2, 94.6)}

        text = table(["account", "transfer"], current, main, "5b78f55c0ffee")

        self.assertIn("**Coverage** (son tam çalışma `5b78f55` ile karşılaştırma)", text)
        self.assertEqual(
            self.rows(text),
            [
                "| account | %97,1 | 🟢 ▲ +0,4 | %87,4 | 0,0 |",
                "| transfer | %95,9 | 🔴 ▼ −1,3 | %94,0 | 🔴 ▼ −0,6 |",
            ],
        )

    def test_tiny_decrease_is_not_shown_as_minus_zero(self):
        current = {"fraud": {"line": (9996, 10000), "branch": (1, 1)}}
        main = {"fraud": {"line": (9999, 10000), "branch": (1, 1)}}

        self.assertEqual(
            self.rows(table(["fraud"], current, main, "abc")),
            ["| fraud | %100,0 | 0,0 | %100,0 | 0,0 |"],
        )

    def test_without_main_result_change_is_a_dash_with_the_reason(self):
        text = table(["fraud"], {"fraud": counts(98.3, 95.3)}, {}, None)

        self.assertEqual(self.rows(text), ["| fraud | %98,3 | — | %95,3 | — |"])
        self.assertIn("karşılaştırılacak bir sonuç yok", text)

    def test_service_missing_from_main_is_a_dash_with_the_reason(self):
        current = {"account": counts(90, 80), "fraud": counts(98.3, 95.3)}

        text = table(["account", "fraud"], current, {"account": counts(90, 80)}, "abc")

        self.assertEqual(
            self.rows(text),
            ["| account | %90,0 | 0,0 | %80,0 | 0,0 |", "| fraud | %98,3 | — | %95,3 | — |"],
        )
        self.assertIn("Karşılaştırılan sonuçta olmayan servisler: fraud", text)

    def test_code_without_branches_has_no_percentage(self):
        nothing = {"fraud": {"line": (1, 1), "branch": (0, 0)}}

        self.assertEqual(
            self.rows(table(["fraud"], nothing, nothing, "abc")),
            ["| fraud | %100,0 | 0,0 | — | — |"],
        )

    def test_lists_services_that_did_not_run_and_that_failed(self):
        text = table(["account", "fraud"], {"account": counts(90, 80)}, {}, None)

        self.assertIn("Testi çalışmayan servisler: fast-gateway, notification, stock, transfer", text)
        self.assertIn("Sonucu alınamayan servisler (testi düştü): fraud", text)

    def test_says_nothing_about_missing_services_when_all_ran(self):
        services = ["account", "fast-gateway", "fraud", "notification", "stock", "transfer"]

        text = table(services, dict.fromkeys(services, counts(90, 80)), {}, None)

        self.assertNotIn("çalışmayan", text)
        self.assertNotIn("alınamayan", text)


class ReadTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)

    def test_adds_up_all_classes(self):
        (self.folder / "fraud.csv").write_text(
            HEADER
            + "fraud,com.bank.fraud,A,9,9,1,3,2,8,9,9,9,9\n"
            + "fraud,com.bank.fraud.web,B,9,9,0,4,0,10,9,9,9,9\n"
        )

        self.assertEqual(read(self.folder), {"fraud": {"line": (18, 20), "branch": (7, 8)}})

    def test_missing_folder_is_no_result(self):
        self.assertEqual(read(self.folder / "yok"), {})

    def test_command_line(self):
        (self.folder / "fraud.csv").write_text(HEADER + "fraud,p,A,9,9,1,3,2,8,9,9,9,9\n")

        output = subprocess.run(
            [
                sys.executable,
                SCRIPTS / "coverage_table.py",
                '["fraud"]',
                self.folder,
                self.folder,
                "5b78f55c0ffee",
            ],
            capture_output=True,
            check=True,
        ).stdout.decode()

        self.assertIn("| fraud | %80,0 | 0,0 | %75,0 | 0,0 |", output)


if __name__ == "__main__":
    unittest.main()
