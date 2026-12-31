-- Existing installations only. Retain department identity and completed history.
START TRANSACTION;
UPDATE md_workshop SET workshop_name='刻模', update_time=NOW()
 WHERE workshop_id=211 AND workshop_code='FORGEFLOW-D001' AND workshop_name='设计制版';
UPDATE md_workstation s JOIN md_workshop w ON w.workshop_id=s.workshop_id
 SET s.workshop_name=w.workshop_name
 WHERE w.workshop_id=211 AND w.workshop_code='FORGEFLOW-D001' AND w.workshop_name='刻模' AND s.workshop_name='设计制版';
UPDATE badge_order_stage s JOIN md_workshop w ON w.workshop_id=s.workshop_id
 SET s.workshop_name_snapshot=w.workshop_name
 WHERE w.workshop_id=211 AND w.workshop_code='FORGEFLOW-D001' AND w.workshop_name='刻模'
 AND s.seq_no=1 AND s.stage_status='WAIT_RECEIVE' AND s.received_at IS NULL AND s.completed_at IS NULL
 AND s.workshop_name_snapshot='设计制版';
COMMIT;
