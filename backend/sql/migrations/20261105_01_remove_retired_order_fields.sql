-- Removes obsolete editable business fields. Original import evidence and flow events remain.
DROP PROCEDURE IF EXISTS remove_retired_order_fields;
DELIMITER $$
CREATE PROCEDURE remove_retired_order_fields()
BEGIN
 IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='pro_workorder' AND column_name='business_process_note') THEN
  ALTER TABLE pro_workorder DROP COLUMN business_process_note;
 END IF;
 IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='history_order_source' AND column_name='progress_date') THEN
  ALTER TABLE history_order_source DROP COLUMN progress_date;
 END IF;
 IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='history_order_source' AND column_name='progress_detail') THEN
  ALTER TABLE history_order_source DROP COLUMN progress_detail;
 END IF;
END$$
DELIMITER ;
CALL remove_retired_order_fields();
DROP PROCEDURE remove_retired_order_fields;
