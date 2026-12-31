"""Offline branch tests of the manager mapper using synthetic data and SQLite."""

from pathlib import Path
import sqlite3
import unittest
from xml.etree import ElementTree


MAPPER = Path(__file__).resolve().parents[2] / "backend/forgeflow-mes/src/main/resources/mapper"


def sql(name):
    """Use the same XML as the MyBatis binding tests, with one fixed non-canceled selection."""
    manager = ElementTree.parse(MAPPER / "badge/BadgeMiniManagerMapper.xml")
    orders = ElementTree.parse(MAPPER / "pro/ProWorkorderMapper.xml")

    def render(node):
        parts = [node.text or ""]
        for tag in node:
            if tag.tag == "include":
                ref = tag.attrib["refid"].split(".")[-1]
                tree = orders if ref == "workorderFilters" else manager
                parts.append(render(tree.find(f"./sql[@id='{ref}']")))
            elif tag.tag == "where":
                parts.append(" where " + render(tag).strip().removeprefix("AND "))
            elif tag.tag == "if" and "params.excludeStatus" in tag.attrib["test"]:
                parts.append(render(tag))
            elif tag.tag == "foreach":
                parts.append("(3)")
            parts.append(tag.tail or "")
        return "".join(parts)

    return (render(manager.find(f"./select[@id='{name}']"))
            .replace("#{params.excludeStatus}", "'CANCELED'").replace("#{params.factoryDate}", ":day"))


class ManagerBoardTest(unittest.TestCase):
    def setUp(self):
        self.db = db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.row_factory = sqlite3.Row
        db.create_function("date_format", 2, lambda value, _: value)
        db.executescript("""
            create table pro_workorder(workorder_id,workorder_code,workorder_name,client_name,status,
                quantity_specified,quantity,quantity_produced,unit_name,unit_of_measure,request_date,update_time,create_time);
            create table badge_order_flow(flow_id,workorder_id,flow_status,current_stage_id,updated_at);
            create table badge_order_stage(stage_id,flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
                workshop_name_snapshot,stage_status,attempt_no,received_at,completed_at,updated_at);
            create table badge_order_flow_event(flow_id,event_type);
            create table mes_partial_rework_batch(workorder_id,root_order_id,parent_order_id);
            create table mes_route_request(workorder_id,kind,status);
            create table pro_feedback(workorder_id,status);
            create table pro_card(workorder_id,card_id);
            create table pro_card_process(card_id,input_time,output_time);
            create table mes_route_movement(workorder_id,stage_id,attempt_no,phase,sample_round,action,quantity);
            create table mes_order_execution(workorder_id,phase,sample_round);
            create table mes_route_receipt(stage_id,attempt_no,got,passed,samples);
            create table mes_print_production_movement(stage_id,attempt_no,quantity);
            create table mes_stamping_batch(stage_id,attempt_no,actual_quantity);
            create table mes_packaging_qc_batch(stage_id,attempt_no,actual_quantity,source_batch_id);
            create table mes_shipping_dispatch(stage_id,attempt_no,workorder_id);
            create table mes_shipping_proof(workorder_id,shipped_quantity);
            create table mes_quality_check(stage_id,attempt_no,round_no,origin,quantity,rejected);
        """)

    def test_summary_and_rows_use_current_flow_and_fall_back_only_without_flow(self):
        db = self.db
        for i, flow in enumerate(["ACTIVE","ACTIVE","ACTIVE","ON_HOLD","SHIPPED","CLOSED",
                                  "CANCELED",None,None,"ACTIVE","ACTIVE",None], 1):
            db.execute("""insert into pro_workorder values(?, ?, '', '', 'CONFIRMED', ?, ?, 0, '件', 'PCS', ?, null, 1)""",
                       (i, str(i), int(i != 1), 0 if i == 1 else 1000, "2026-12-25" if i != 3 else None))
            if flow:
                db.execute("insert into badge_order_flow values(?,?,?,null,1)", (i, i, flow))
        db.executescript("""
            insert into badge_order_stage values(1,1,1,1,1,'FORGEFLOW-N001','黑白稿','DONE',1,1,1,1);
            insert into badge_order_stage values(2,2,2,2,2,'FORGEFLOW-N002','刻模','IN_PROGRESS',1,1,null,1);
            insert into badge_order_flow_event values(3,'LOT_CLAIM'),(4,'REWORK_RESET');
            insert into pro_feedback values(1,'REWORK'),(8,'REWORK');
            insert into pro_card values(12,101);
            insert into pro_card_process values(101,1,null);
            insert into mes_partial_rework_batch values(10,4,4);
            update pro_workorder set status='CANCELED' where workorder_id=11;
        """)
        for day, overdue in [("2026-12-25", 0), ("2026-12-26", 6)]:
            rows = {r["workorderId"]: r for r in db.execute(sql("selectBoardOrders"), {"day": day})}
            self.assertEqual(set(rows), {1,2,3,4,5,6,8,9,12})
            self.assertEqual([i for i, row in sorted(rows.items()) if row["productionStatus"] == "PENDING"], [1,9])
            self.assertEqual([i for i, row in sorted(rows.items()) if row["reworkOccurred"]], [4,8])
            self.assertEqual([i for i, row in sorted(rows.items()) if row["productionStatus"] == "FINISHED"], [5,6])
            self.assertEqual(sum(row["overdue"] for row in rows.values()), overdue)
            self.assertIsNone(rows[1]["quantity"])
            self.assertEqual(rows[5]["quantity"], 1000)
            summary = db.execute(sql("selectOrderSummary"), {"day":day}).fetchone()
            self.assertEqual(dict(summary), {"totalOrders":9, "pendingOrders":2, "inProgressOrders":5,
                                             "finishedOrders":2, "reworkOrders":2, "overdueOrders":overdue})

    def test_actual_counts_are_scoped_to_current_attempt_without_duplicate_inspections(self):
        db = self.db
        for i in range(1, 7):
            db.execute("insert into badge_order_stage values(?,3,3,?,?,'CODE','部门','DONE',2,1,2,2)", (i, i, i))
        db.executescript("""
            insert into mes_order_execution values(3,'BULK',2);
            insert into mes_route_movement values(3,1,2,'BULK',2,'REPORT',40),(3,1,2,'BULK',2,'REPORT',60),
                (3,1,1,'BULK',2,'REPORT',400),(3,1,2,'SAMPLE',1,'REPORT',8),(3,1,2,'BULK',2,'CHECK',100);
            insert into mes_quality_check values(1,2,1,'LOT',100,3),(1,2,2,'LOT',3,0);
            insert into mes_route_receipt values(2,2,0,0,null);
            insert into mes_packaging_qc_batch values(4,2,98,null),(4,2,98,101);
            insert into mes_print_production_movement values(5,2,82),(5,2,17);
            insert into mes_shipping_dispatch values(6,2,3);
            insert into mes_shipping_proof values(3,98);
        """)
        rows = list(db.execute(sql("selectStageProgress")))
        self.assertEqual([cell["quantityReported"] for cell in rows], [100, 0, None, 98, 99, 98])
        self.assertEqual(rows[0]["quantityCompleted"], 100)
        self.assertIsNone(rows[2]["quantityCompleted"])
