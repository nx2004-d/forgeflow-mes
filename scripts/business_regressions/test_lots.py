"""Offline checks for the lot regression harness. No test server or credentials needed."""

from unittest import TestCase
from unittest.mock import Mock
from uuid import UUID

from .lots import LotOrder, denied, production_only, race


class LotHarnessTest(TestCase):
    def setUp(self):
        self.order = LotOrder(None, 12, "798877", "铁", 1000)
        self.view = {
            "workorderId": 12, "serialNo": "798877", "version": 7, "revision": 2,
            "stageId": 30, "attemptNo": 1,
            "lots": [{"lotId": 33, "stageId": 40, "attemptNo": 2, "quantity": 600}],
        }

    def test_stage_context_comes_from_the_physical_lot(self):
        first = self.order.body(self.view, "CLAIM", quantity=1100)
        self.assertNotIn("lotId", first)
        self.assertEqual(first["stageId"], 30)
        lot = self.view["lots"][0]
        moved = self.order.body(self.view, "RECEIVE", lot, quantity=580)
        op = moved.pop("operationId")
        self.assertEqual(str(UUID(op)), op)
        self.assertNotEqual(first["operationId"], op)
        self.assertEqual(moved, {
            "stageId": 40, "attemptNo": 2, "lotId": 33, "expectedVersion": 7, "revision": 2,
            "action": "RECEIVE", "quantity": 580,
        })
        with self.assertRaises(AssertionError):
            self.order.body(dict(self.view, workorderId=13), "RECEIVE", lot, quantity=580)

    def test_rejection_requires_a_known_code_and_no_side_effect(self):
        reject = Mock(side_effect=AssertionError("POST /lots returned code 409: conflict"))
        denied(lambda: "unchanged", reject, 409)
        with self.assertRaises(AssertionError):
            denied(Mock(side_effect=["before", "after"]), reject, 409)
        for unexpected in (lambda: {}, Mock(side_effect=AssertionError("POST /lots returned HTTP 500: error")),
                           Mock(side_effect=AssertionError("not a service response 409:"))):
            with self.assertRaises(AssertionError):
                denied(lambda: "same", unexpected, 409)

    def test_only_expected_http_404_can_have_an_empty_body(self):
        missing = Mock(side_effect=AssertionError("GET /mes/plating/mobile/tasks?search=92 returned HTTP 404: "))
        denied(lambda: "same", missing, 404)
        with self.assertRaises(AssertionError):
            denied(lambda: "same", missing, 403)
        for status in ("code 404", "HTTP 403", "HTTP 409", "HTTP 500"):
            with self.subTest(status=status), self.assertRaises(AssertionError):
                denied(lambda: "same", Mock(side_effect=AssertionError(f"GET /lots returned {status}: ")),
                       403, 404, 409, 500)

    def test_competing_actions_need_exactly_one_winner(self):
        rejected = Mock(side_effect=AssertionError("POST /lots returned HTTP 409: stale"))
        self.assertEqual(race(lambda: {"version": 9}, rejected), (0, {"version": 9}))
        with self.assertRaises(AssertionError):
            race(lambda: {"version": 9}, lambda: {"version": 10})
        with self.assertRaises(AssertionError):
            race(rejected, rejected)

    def test_private_fields_on_nested_batches_and_issues_are_rejected(self):
        production_only([{"lots": [{"lotId": 101, "quantity": 20}]}])
        for key in ("clientName", "address", "storageKey", "finance"):
            with self.assertRaises(AssertionError):
                production_only([{"lots": [{"issues": [{key: "synthetic"}]}]}])

    def test_history_detects_extra_moves_and_operation_reuse(self):
        env = Mock()
        order = LotOrder(env, 12, "798877", "铁", 1000)
        row = 'REPORT\t5\toperation1\t{"quantity": 10}\t{"lotId": 7}\t2026-12-23 08:15:00'
        env.sql.return_value = row
        self.assertEqual(order.history("REPORT"), [("REPORT", 5, {"quantity": 10}, {"lotId": 7})])
        for duplicate in (row, row.replace("operation1", "operation2")):
            env.sql.return_value = row + "\n" + duplicate
            with self.assertRaises(AssertionError):
                order.history("REPORT")
