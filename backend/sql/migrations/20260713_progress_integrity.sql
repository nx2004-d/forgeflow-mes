-- FORGEFLOW MES progress integrity migration.
-- Safe to run repeatedly on MySQL 8.

update md_workshop
set attr3 = case workshop_code
    when 'FORGEFLOW-D001' then 10
    when 'FORGEFLOW-D002' then 20
    when 'FORGEFLOW-D003' then 30
    when 'FORGEFLOW-D004' then 40
    else attr3
end
where workshop_code in ('FORGEFLOW-D001', 'FORGEFLOW-D002', 'FORGEFLOW-D003', 'FORGEFLOW-D004');

update pro_feedback
set attr1 = 'FORGEFLOW_MOBILE_SCAN'
where feedback_channel = 'SCAN'
  and attr1 = 'BADGE_SCAN';

delete older
from pro_feedback older
join pro_feedback newer
  on newer.workorder_id = older.workorder_id
 and newer.workstation_id = older.workstation_id
 and newer.status = older.status
 and newer.attr1 = older.attr1
 and newer.record_id > older.record_id
where older.attr1 = 'FORGEFLOW_MOBILE_SCAN';

set @index_exists = (
    select count(*)
    from information_schema.statistics
    where table_schema = database()
      and table_name = 'pro_feedback'
      and index_name = 'uk_badge_scan_status'
);
set @create_index_sql = if(
    @index_exists = 0,
    'alter table pro_feedback add unique key uk_badge_scan_status (workorder_id, workstation_id, status, attr1)',
    'select 1'
);
prepare create_index_statement from @create_index_sql;
execute create_index_statement;
deallocate prepare create_index_statement;

delete token
from badge_public_token token
left join pro_workorder workorder on workorder.workorder_id = token.workorder_id
where workorder.workorder_id is null;
