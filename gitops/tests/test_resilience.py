import unittest
from decimal import Decimal

from resilience import Outcome, problems


def consistent(**changes):
    fields = {
        "started": {"a": "COMPLETED", "b": "REJECTED", "c": "COMPLETED"},
        "paid": {"a", "c"},
        "captured": {"a", "c"},
        "held": set(),
        "notified": {"a", "b", "c"},
        "balance_drop": Decimal("3.00"),
        "captured_total": Decimal("3.00"),
    }
    return Outcome(**{**fields, **changes})


class ProblemsTest(unittest.TestCase):
    def test_consistent_run_has_no_problem(self):
        self.assertEqual(problems(consistent(), expected=3), [])

    def test_transfer_that_never_reached_the_database(self):
        self.assertIn("4 işlem beklendi, 3 kayıt var", problems(consistent(), expected=4))

    def test_unfinished_transfer(self):
        started = {"a": "COMPLETED", "b": "PENDING", "c": "COMPLETED"}
        self.assertIn("sonuçlanmadı: b", problems(consistent(started=started), expected=3))

    def test_paid_without_capture(self):
        self.assertIn(
            "ödendi ama hesaptan düşmedi: c", problems(consistent(captured={"a"}), expected=3)
        )

    def test_captured_without_payment(self):
        self.assertIn(
            "hesaptan düştü ama ödenmedi: c", problems(consistent(paid={"a"}), expected=3)
        )

    def test_customer_sees_another_outcome_than_the_bank(self):
        started = {"a": "COMPLETED", "b": "REJECTED", "c": "FAILED"}
        self.assertIn(
            "müşteriye bildirilen sonuç ödemeyle uyuşmuyor: c",
            problems(consistent(started=started), expected=3),
        )

    def test_hold_left_behind(self):
        self.assertIn("bloke açıkta kaldı: b", problems(consistent(held={"b"}), expected=3))

    def test_balance_drop_differs_from_captures(self):
        self.assertIn(
            "bakiye 2.00 düştü, düşmesi gereken 3.00",
            problems(consistent(balance_drop=Decimal("2.00")), expected=3),
        )

    def test_missing_notification(self):
        self.assertIn("bildirimi yok: b", problems(consistent(notified={"a", "c"}), expected=3))


if __name__ == "__main__":
    unittest.main()
