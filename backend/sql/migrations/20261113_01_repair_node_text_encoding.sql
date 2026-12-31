SET NAMES utf8mb4;

-- Repair node text inserted through a latin1 client during the initial cutover.
UPDATE md_workshop
SET workshop_name = CASE workshop_code
    WHEN 'FORGEFLOW-N001' THEN '黑白稿'
    WHEN 'FORGEFLOW-N002' THEN '模具照片'
    WHEN 'FORGEFLOW-N003' THEN '锌合金胚'
    WHEN 'FORGEFLOW-N004' THEN '冲压过程'
    WHEN 'FORGEFLOW-N005' THEN '冲压品检'
    WHEN 'FORGEFLOW-N006' THEN '抛光'
    WHEN 'FORGEFLOW-N007' THEN '磨石'
    WHEN 'FORGEFLOW-N008' THEN '电镀前'
    WHEN 'FORGEFLOW-N009' THEN '电镀后'
    WHEN 'FORGEFLOW-N010' THEN '胚子清洗'
    WHEN 'FORGEFLOW-N011' THEN '上色过程'
    WHEN 'FORGEFLOW-N012' THEN '加主剂'
    WHEN 'FORGEFLOW-N013' THEN '上色打样过程'
    WHEN 'FORGEFLOW-N014' THEN '上色打样样品'
    WHEN 'FORGEFLOW-N015' THEN '印刷样品'
    WHEN 'FORGEFLOW-N016' THEN '去印刷'
    WHEN 'FORGEFLOW-N017' THEN '印刷回'
    WHEN 'FORGEFLOW-N018' THEN '大货照片'
    WHEN 'FORGEFLOW-N019' THEN '电镀品检'
    WHEN 'FORGEFLOW-N020' THEN '包装品检'
    WHEN 'FORGEFLOW-N021' THEN '出货'
    WHEN 'FORGEFLOW-N022' THEN '入UV'
    WHEN 'FORGEFLOW-N023' THEN 'UV打印'
    WHEN 'FORGEFLOW-N024' THEN '出UV'
    ELSE workshop_name
END,
remark = CASE workshop_code
    WHEN 'FORGEFLOW-N001' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N002' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N003' THEN '上线优先级 2'
    WHEN 'FORGEFLOW-N004' THEN '上线优先级 3'
    WHEN 'FORGEFLOW-N005' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N006' THEN '上线优先级 3'
    WHEN 'FORGEFLOW-N007' THEN '上线优先级 3'
    WHEN 'FORGEFLOW-N008' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N009' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N010' THEN '上线优先级 2'
    WHEN 'FORGEFLOW-N011' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N012' THEN '上线优先级 3'
    WHEN 'FORGEFLOW-N013' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N014' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N015' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N016' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N017' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N018' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N019' THEN '上线优先级 2'
    WHEN 'FORGEFLOW-N020' THEN '上线优先级 1'
    WHEN 'FORGEFLOW-N021' THEN '上线优先级 2'
    WHEN 'FORGEFLOW-N022' THEN '上线优先级 2'
    WHEN 'FORGEFLOW-N023' THEN '上线优先级 2'
    WHEN 'FORGEFLOW-N024' THEN '上线优先级 2'
    ELSE remark
END
WHERE workshop_code LIKE 'FORGEFLOW-N%';

UPDATE badge_order_stage s
JOIN md_workshop w ON w.workshop_id = s.workshop_id
SET s.workshop_name_snapshot = w.workshop_name
WHERE w.workshop_code LIKE 'FORGEFLOW-N%';
