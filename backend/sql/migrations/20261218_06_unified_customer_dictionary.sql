-- 合并客户编号、客户名称至一个开单词典分类，不推断未知的编号与名称对应关系。
-- 订单中的 clientCode 文本和词典历史日志保持原样。
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS forgeflow_unified_customer_dictionary_20261218;
DELIMITER $$
CREATE PROCEDURE forgeflow_unified_customer_dictionary_20261218()
BEGIN
  DECLARE EXIT HANDLER FOR SQLEXCEPTION
  BEGIN
    ROLLBACK;
    RESIGNAL;
  END;

  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_order_dict_item' AND column_name='customer_number') THEN
    ALTER TABLE mes_order_dict_item ADD COLUMN customer_number VARCHAR(64) NULL COMMENT '客户编号（客户分类选填）' AFTER en_name;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='mes_order_dict_item' AND index_name='uk_order_dict_item_customer_number') THEN
    ALTER TABLE mes_order_dict_item ADD UNIQUE KEY uk_order_dict_item_customer_number (category_code, customer_number);
  END IF;

  START TRANSACTION;
  INSERT IGNORE INTO mes_order_dict_category(category_code,category_name,target_field,field_label,sort_order,enabled,remark)
    VALUES ('customer','客户','clientCode','客户',70,1,'统一客户词典，客户编号选填');

  -- 两个旧分类可能有同名记录，优先保留启用词条，同状态优先客户名称分类。
  -- 冲突的原记录继续保存在旧分类中，避免丢失别名、状态或历史审计 ID。
  UPDATE mes_order_dict_item i
  LEFT JOIN mes_order_dict_item existing ON existing.category_code='customer' AND existing.zh_name=i.zh_name
  LEFT JOIN mes_order_dict_item competing ON competing.zh_name=i.zh_name
    AND competing.category_code IN ('customer_no','customer_name')
    AND (competing.enabled>i.enabled OR (competing.enabled=i.enabled AND competing.category_code='customer_name' AND i.category_code='customer_no'))
  LEFT JOIN mes_order_dict_item numbered ON numbered.category_code='customer' AND numbered.customer_number=i.zh_name
  SET i.customer_number=CASE WHEN i.category_code='customer_no' AND CHAR_LENGTH(i.zh_name)<=64 AND numbered.id IS NULL THEN i.zh_name ELSE i.customer_number END,
      i.category_code='customer'
  WHERE i.category_code IN ('customer_no','customer_name') AND existing.id IS NULL AND competing.id IS NULL;

  -- 同名且启用的旧词条可能有不同别名。保留原行，同时将可安全容纳的别名补充到统一词条。
  UPDATE mes_order_dict_item i
  JOIN mes_order_dict_item archived ON archived.zh_name=i.zh_name
    AND archived.category_code IN ('customer_no','customer_name') AND archived.enabled=1
  SET i.aliases=JSON_MERGE_PRESERVE(i.aliases, archived.aliases)
  WHERE i.category_code='customer' AND i.enabled=1
    AND JSON_VALID(i.aliases) AND JSON_VALID(archived.aliases)
    AND NOT JSON_CONTAINS(i.aliases, archived.aliases)
    AND CHAR_LENGTH(JSON_MERGE_PRESERVE(i.aliases, archived.aliases))<=1024;

  UPDATE mes_order_dict_category SET enabled=0, target_field=NULL
  WHERE category_code IN ('customer_no','customer_name') AND (enabled<>0 OR target_field IS NOT NULL);
  COMMIT;
END$$
DELIMITER ;
CALL forgeflow_unified_customer_dictionary_20261218();
DROP PROCEDURE IF EXISTS forgeflow_unified_customer_dictionary_20261218;
