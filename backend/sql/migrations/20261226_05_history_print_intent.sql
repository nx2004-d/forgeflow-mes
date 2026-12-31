-- Match PrintIntent for newly evaluated orders. Existing routes and assignments stay untouched.
SET NAMES utf8mb4;

CREATE OR REPLACE SQL SECURITY INVOKER VIEW mes_route_source_v AS
WITH order_notes AS (
    SELECT workorder_id, process_requirements, material_description, quantity_specified, quantity,
           CONCAT_WS(',',process_requirements,production_instructions,remark) AS print_note
    FROM pro_workorder
), print_flags AS (
    SELECT order_notes.*, REGEXP_REPLACE(print_note,
           '(无需|不需要|不做|不用|不要|取消|没有|无须|不|无|免)[[:space:]]*(做[[:space:]]*)?(UV[[:space:]]*(3D[[:space:]]*)?(印刷)?|丝网印刷|丝网印|印刷|丝印|移印|数码印刷|数码印|喷印|胶印|Offset[[:space:]]+Print|印样)|(UV[[:space:]]*(3D[[:space:]]*)?(印刷)?|丝网印刷|丝网印|印刷|丝印|移印|数码印刷|数码印|喷印|胶印|Offset[[:space:]]+Print|印样)[[:space:]]*(已取消|取消|不用做|不做)(?![[:space:]]*(样品|打样|大货|量产))',
           '',1,0,'i') AS remaining_note
    FROM order_notes
)
SELECT workorder_id,
    CASE WHEN process_requirements NOT REGEXP '烤漆|仿珐琅' THEN NULL
         WHEN process_requirements LIKE '%烤漆%' AND process_requirements LIKE '%仿珐琅%' THEN '待核对'
         WHEN process_requirements REGEXP '(不做|无需|不用|不需要|不要|取消|非|没有|无须|免|无)[[:space:]]*(烤漆|仿珐琅)' THEN '待核对'
         WHEN process_requirements LIKE '%烤漆%' THEN '烤漆'
         WHEN process_requirements LIKE '%仿珐琅%' THEN '仿珐琅' END AS craft,
    CASE WHEN TRIM(material_description) IN ('铜','铁','铝','锌合金','压合金') THEN TRIM(material_description) END AS material,
    CASE WHEN quantity_specified=1 AND quantity BETWEEN 1 AND 2147483647 AND quantity=FLOOR(quantity)
         THEN CAST(quantity AS SIGNED) END AS quantity,
    CASE WHEN REGEXP_LIKE(print_note,
              '(仅|只)[[:space:]]*印样|是否[[:space:]]*(需要[[:space:]]*)?(UV[[:space:]]*(3D[[:space:]]*)?(印刷)?|丝网印刷|丝网印|印刷|丝印|移印|数码印刷|数码印|喷印|胶印|Offset[[:space:]]+Print|印样)|(UV[[:space:]]*(3D[[:space:]]*)?(印刷)?|丝网印刷|丝网印|印刷|丝印|移印|数码印刷|数码印|喷印|胶印|Offset[[:space:]]+Print|印样)[[:space:]]*(样品|打样|大货|量产)?[[:space:]]*(待确认|未确认|待定|[?？])', 'i') THEN NULL
         WHEN REGEXP_LIKE(remaining_note,
              '(UV[[:space:]]*(3D[[:space:]]*)?(印刷)?|丝网印刷|丝网印|印刷|丝印|移印|数码印刷|数码印|喷印|胶印|Offset[[:space:]]+Print|印样)', 'i')
              THEN IF(remaining_note=print_note,1,NULL)
         ELSE 0 END AS needs_print
FROM print_flags;
