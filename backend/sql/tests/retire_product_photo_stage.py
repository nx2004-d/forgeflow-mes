"""Exercise the N018 migration on a disposable, empty pre-upgrade forgeflow_test database."""

import argparse
from pathlib import Path
import re
import subprocess


MIGRATION = Path(__file__).resolve().parents[1] / "migrations/20261215_01_retire_product_photo_stage.sql"
CASES = [
    # name, current workshop suffix, current status, flow status
    ("before", 17, "IN_PROGRESS", "ACTIVE"),
    ("wait", 18, "WAIT_RECEIVE", "ACTIVE"),
    ("working", 18, "IN_PROGRESS", "ACTIVE"),
    ("after", 20, "IN_PROGRESS", "ACTIVE"),
    ("hold", 17, "REWORK_HOLD", "ON_HOLD"),
    ("closed", 99, "DONE", "CLOSED"),
    ("cancel", 99, "CANCELED", "CANCELED"),
    ("other", 17, "IN_PROGRESS", "ACTIVE"),  # already has a direct route
]


def fixture(name, current, status, flow):
    business = {"CLOSED": "FINISHED", "CANCELED": "CANCELED"}.get(flow, "CONFIRMED")
    return f"""
    INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,
        unit_of_measure,ancestors,quantity,status) VALUES ('{name}','Synthetic','TEST',1,'TEST','Test','pcs','0',8,'{business}');
    SET @wo=LAST_INSERT_ID();
    INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,created_at,updated_at)
    VALUES (@wo,'{flow}','synthetic',UUID(),1,NOW(),NOW());
    SET @flow=LAST_INSERT_ID();
    INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
        workshop_name_snapshot,stage_status,attempt_no,updated_at)
    SELECT @flow,@wo,ROW_NUMBER() OVER(ORDER BY attr3),workshop_id,workshop_code,workshop_name,
        CASE WHEN '{flow}'='CANCELED' THEN 'CANCELED' WHEN attr3<{current * 10} THEN 'DONE'
             WHEN attr3={current * 10} THEN '{status}' ELSE 'BLOCKED' END,2,NOW()
    FROM md_workshop WHERE enable_flag='Y' AND attr3 IN (150,160,170,180,200,210)
        AND ('{name}'<>'other' OR attr3<>180);
    UPDATE badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id
    SET f.current_stage_id=s.stage_id WHERE f.flow_id=@flow AND s.workshop_code_snapshot='FORGEFLOW-N{current:03}';
    """


def run(container):
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", container):
        raise ValueError("Expected a Docker container name or ID")
    command = [
        "docker", "exec", "-i", container, "sh", "-ec",
        'test "$MYSQL_DATABASE" = forgeflow_test; export MYSQL_PWD="$MYSQL_PASSWORD"; '
        'exec mysql --protocol=TCP --host=127.0.0.1 --user="$MYSQL_USER" --database=forgeflow_test '
        '--default-character-set=utf8mb4 --batch --skip-column-names',
    ]

    def sql(statement, error=None):
        result = subprocess.run(command, input=statement, capture_output=True, encoding="utf-8", timeout=90)
        if error:
            if result.returncode == 0 or error not in result.stderr:
                raise AssertionError(f"Expected migration guard {error}: {result.stderr}")
        elif result.returncode:
            raise RuntimeError(result.stderr)
        return result.stdout.strip()

    def check(query, expected):
        actual = sql(query)
        if actual != expected:
            raise AssertionError(f"{query}\nExpected {expected!r}, got {actual!r}")

    check("SELECT DATABASE(),COUNT(*) FROM pro_workorder", "forgeflow_test\t0")
    check("SELECT GROUP_CONCAT(workshop_code ORDER BY attr3) FROM md_workshop "
          "WHERE enable_flag='Y' AND attr3 IN (150,160,170,180,200,210)",
          "FORGEFLOW-N015,FORGEFLOW-N016,FORGEFLOW-N017,FORGEFLOW-N018,FORGEFLOW-N020,FORGEFLOW-N021")
    migration = MIGRATION.read_text(encoding="utf-8")
    sql("START TRANSACTION;\n" + "".join(fixture(*case) for case in CASES) + """
    INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
        workshop_name_snapshot,stage_status,updated_at)
    SELECT f.flow_id,w.workorder_id,-1,1,'OLD','Historical','DONE',NOW()
    FROM badge_order_flow f JOIN pro_workorder w USING(workorder_id) WHERE w.workorder_code='working';
    INSERT INTO badge_order_stage_photo(workorder_id,stage_id,attempt_no,operation_id,request_hash,original_name,
        storage_key,mime_type,sha256,size_bytes,width_px,height_px,created_by)
    SELECT s.workorder_id,s.stage_id,s.attempt_no,UUID(),REPEAT('a',64),'test.jpg','synthetic/test.jpg',
        'image/jpeg',REPEAT('b',64),32,1,1,1 FROM badge_order_stage s JOIN pro_workorder w USING(workorder_id)
    WHERE w.workorder_code='working' AND s.workshop_code_snapshot='FORGEFLOW-N018';
    INSERT INTO mes_print_production_movement(stage_id,attempt_no,operation_id,workorder_id,quantity,actor_id)
    SELECT s.stage_id,s.attempt_no,UUID(),s.workorder_id,IF(s.workshop_code_snapshot='FORGEFLOW-N016',8,7),1
    FROM badge_order_stage s JOIN pro_workorder w USING(workorder_id)
    WHERE w.workorder_code IN ('before','wait') AND s.workshop_code_snapshot IN ('FORGEFLOW-N016','FORGEFLOW-N017');
    INSERT INTO mes_stage_exception_trial(workorder_id) SELECT workorder_id FROM pro_workorder WHERE workorder_code='after';
    INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,target_attempt_no,
        original_quantity,quantity,original_reference,reference,status,reason,requested_by)
    SELECT s.workorder_id,'EXCEPTION',s.stage_id,s.attempt_no,t.stage_id,t.attempt_no,8,8,'batch','batch','PENDING','test',1
    FROM mes_stage_exception_trial x JOIN badge_order_stage s USING(workorder_id)
    JOIN badge_order_stage t ON t.flow_id=s.flow_id AND t.seq_no=s.seq_no+1 WHERE s.workshop_code_snapshot='FORGEFLOW-N018';
    COMMIT;
    """)

    snapshot = """
        SELECT * FROM md_workshop ORDER BY workshop_id;
        SELECT * FROM badge_order_flow ORDER BY flow_id;
        SELECT * FROM badge_order_stage ORDER BY stage_id;
        SELECT * FROM badge_order_flow_event ORDER BY event_id;
    """
    preserved = """
        SELECT stage_id,flow_id,workorder_id,workshop_id,workshop_code_snapshot,attempt_no,received_by,received_at,
               completed_by,completed_at FROM badge_order_stage ORDER BY stage_id;
        SELECT * FROM badge_order_stage_photo ORDER BY photo_id;
        SELECT * FROM mes_stage_exception_case ORDER BY case_id;
        SELECT * FROM mes_stage_delivery_correction ORDER BY correction_id;
        SELECT * FROM mes_print_production_movement ORDER BY operation_id;
        SELECT f.*,s.* FROM badge_order_flow f JOIN pro_workorder w USING(workorder_id)
        JOIN badge_order_stage s ON s.flow_id=f.flow_id WHERE w.workorder_code IN ('closed','cancel','other') ORDER BY s.stage_id;
    """

    def blocked(reason):
        before = sql(snapshot + preserved)
        sql(migration, reason)
        check(snapshot + preserved, before)

    blocked("异常实收")
    sql("UPDATE mes_stage_exception_case SET status='REJECTED' WHERE reference='batch'")
    blocked("驳回补报")
    sql("""
        INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,target_attempt_no,
            original_quantity,quantity,original_reference,reference,status,reason,requested_by,reviewed_by)
        SELECT workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,target_attempt_no,
            8,8,'batch','batch','APPROVED','test',1,2 FROM mes_stage_exception_case WHERE reference='batch';
        INSERT INTO mes_stage_delivery_correction(case_id,workorder_id,target_workorder_id,old_quantity,new_quantity,
            old_reference,new_reference,status,reason,requested_by)
        SELECT case_id,workorder_id,workorder_id,8,7,'batch','batch','PENDING','test',1
        FROM mes_stage_exception_case WHERE status='APPROVED';
    """)
    blocked("待确认更正")
    sql("UPDATE mes_stage_delivery_correction SET status='REJECTED' WHERE status='PENDING'")
    blocked("送出 8 件与回厂 7 件")
    sql("""
        INSERT INTO mes_print_production_movement(stage_id,attempt_no,operation_id,workorder_id,quantity,actor_id)
        SELECT s.stage_id,s.attempt_no,UUID(),s.workorder_id,1,1 FROM badge_order_stage s JOIN pro_workorder w USING(workorder_id)
        WHERE w.workorder_code='wait' AND s.workshop_code_snapshot='FORGEFLOW-N017';
        INSERT INTO mes_stage_exception_trial(workorder_id) SELECT workorder_id FROM pro_workorder WHERE workorder_code='working';
        INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,target_attempt_no,
            original_quantity,quantity,original_reference,reference,status,reason,requested_by,reviewed_by)
        SELECT s.workorder_id,'EXCEPTION',s.stage_id,s.attempt_no,t.stage_id,t.attempt_no,7,7,'partial','partial','APPROVED','test',1,2
        FROM pro_workorder w JOIN badge_order_stage s USING(workorder_id)
        JOIN badge_order_stage t ON t.flow_id=s.flow_id AND t.seq_no=s.seq_no+1
        WHERE w.workorder_code='working' AND s.workshop_code_snapshot='FORGEFLOW-N017';
    """)
    blocked("已确认实收 7 件")
    sql("""
        INSERT INTO mes_stage_exception_case(workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,target_attempt_no,
            original_quantity,quantity,original_reference,reference,status,reason,requested_by,reviewed_by)
        SELECT workorder_id,kind,source_stage_id,source_attempt_no,target_stage_id,target_attempt_no,
            1,1,'rest','rest','APPROVED','test',1,2 FROM mes_stage_exception_case WHERE reference='partial';
    """)
    before = sql(preserved)
    sql(migration)
    check(preserved, before)
    check("SELECT enable_flag,attr1 FROM md_workshop WHERE workshop_code='FORGEFLOW-N018'", "N\tRETIRED_FLOW")
    check("SELECT COUNT(*) FROM badge_order_stage_photo p JOIN badge_order_stage s USING(stage_id) "
          "WHERE s.seq_no=-2 AND s.stage_status='IN_PROGRESS' AND p.storage_key='synthetic/test.jpg'", "1")
    check("SELECT COUNT(*) FROM badge_order_flow_event WHERE event_type='FLOW_RECONFIGURED'", "5")
    check("SELECT COUNT(*) FROM badge_order_flow_event", "7")
    check("SELECT COUNT(*) FROM badge_order_flow_event e JOIN badge_order_stage s USING(stage_id) "
          "WHERE e.event_type='HANDOFF_READY' AND e.source='SYSTEM' AND e.actor_user_id IS NULL "
          "AND e.from_status='BLOCKED' AND e.to_status='WAIT_RECEIVE' AND e.attempt_no=s.attempt_no "
          "AND s.handed_off_at=e.created_at AND s.workshop_code_snapshot='FORGEFLOW-N020'", "2")
    check("""
        SELECT w.workorder_code,f.flow_status,f.version,RIGHT(n.workshop_code_snapshot,4),n.stage_status,
            GROUP_CONCAT(CONCAT(s.seq_no,RIGHT(s.workshop_code_snapshot,4)) ORDER BY s.seq_no)
        FROM badge_order_flow f JOIN pro_workorder w USING(workorder_id)
        JOIN badge_order_stage n ON n.stage_id=f.current_stage_id
        JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.seq_no>0 WHERE f.version=1
        GROUP BY w.workorder_code,f.flow_status,f.version,n.workshop_code_snapshot,n.stage_status ORDER BY w.workorder_code
    """, "\n".join(row + "\t1N015,2N016,3N017,4N020,5N021" for row in [
        "after\tACTIVE\t1\tN020\tIN_PROGRESS", "before\tACTIVE\t1\tN017\tIN_PROGRESS",
        "hold\tON_HOLD\t1\tN017\tREWORK_HOLD", "wait\tACTIVE\t1\tN020\tWAIT_RECEIVE",
        "working\tACTIVE\t1\tN020\tWAIT_RECEIVE",
    ]))
    once = sql(snapshot + preserved)
    sql(migration)
    check(snapshot + preserved, once)
    print("PASS: N018 guards, rollback, active routes, pending packaging, history, photos, quantities and replay")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mysql_container")
    run(parser.parse_args().mysql_container)
