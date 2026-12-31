-- Generic order fields and fictional examples. Customer records are configured locally.
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_order_dict_category (
  id BIGINT NOT NULL AUTO_INCREMENT,
  category_code VARCHAR(64) NOT NULL COMMENT '分类编码，如 process',
  category_name VARCHAR(64) NOT NULL COMMENT '分类名称，如 工艺',
  target_field VARCHAR(64) DEFAULT NULL COMMENT '对应 productionSheet 字段 key；未上页面为 NULL',
  field_label VARCHAR(64) DEFAULT NULL COMMENT '页面字段标签，如 工艺',
  sort_order INT NOT NULL DEFAULT 100 COMMENT '分类排序',
  enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '1 启用 0 停用',
  remark VARCHAR(255) NOT NULL DEFAULT '' COMMENT '备注',
  create_by VARCHAR(64) NOT NULL DEFAULT '',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) NOT NULL DEFAULT '',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_dict_category_code (category_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开单词典-分类';

CREATE TABLE IF NOT EXISTS mes_order_dict_item (
  id BIGINT NOT NULL AUTO_INCREMENT,
  category_code VARCHAR(64) NOT NULL COMMENT '所属分类编码',
  zh_name VARCHAR(128) NOT NULL COMMENT '中文主词（下拉显示/写入订单的文本）',
  en_name VARCHAR(255) NOT NULL DEFAULT '' COMMENT '英文名称',
  aliases VARCHAR(1024) NOT NULL DEFAULT '[]' COMMENT '同义词/别名 JSON 数组，仅用于搜索命中',
  group_name VARCHAR(64) NOT NULL DEFAULT '' COMMENT '分组名（下拉分组显示）',
  sort_order INT NOT NULL DEFAULT 100 COMMENT '组内排序',
  enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '1 启用 0 停用',
  source VARCHAR(32) NOT NULL DEFAULT '手工' COMMENT '词条来源',
  remark VARCHAR(500) NOT NULL DEFAULT '' COMMENT '备注/规范化说明',
  create_by VARCHAR(64) NOT NULL DEFAULT '',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_by VARCHAR(64) NOT NULL DEFAULT '',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_dict_item_cat_zh (category_code, zh_name),
  KEY idx_order_dict_item_cat_sort (category_code, enabled, sort_order),
  KEY idx_order_dict_item_zh (zh_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开单词典-词条';

CREATE TABLE IF NOT EXISTS mes_order_dict_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  item_id BIGINT DEFAULT NULL COMMENT '相关词条 id',
  category_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '分类编码',
  action VARCHAR(16) NOT NULL COMMENT 'CREATE/UPDATE/STATUS/ENABLE/DISABLE/MERGE/IMPORT',
  operator_id BIGINT DEFAULT NULL,
  operator_name VARCHAR(64) NOT NULL DEFAULT '',
  before_json MEDIUMTEXT DEFAULT NULL,
  after_json MEDIUMTEXT DEFAULT NULL,
  remark VARCHAR(500) NOT NULL DEFAULT '',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_order_dict_log_item (item_id, created_at),
  KEY idx_order_dict_log_cat (category_code, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='开单词典-变更日志';

-- 分类
INSERT IGNORE INTO mes_order_dict_category(category_code,category_name,target_field,field_label,sort_order,enabled,remark) VALUES
('urgent','急件',NULL,NULL,10,1,''),
('order_type','类型','businessOrderType','类型',20,1,''),
('usage','用途','productName','产品',30,1,''),
('process','工艺','processRequirements','工艺',40,1,''),
('spare','余量',NULL,NULL,50,1,''),
('packaging','包装','packagingRequirements','包装',60,1,''),
('customer_no','客户#','clientCode','客户',70,1,''),
('customer_name','客户名','clientCode','客户',80,1,''),
('sales','业务',NULL,NULL,90,1,''),
('size','尺寸','sizeDescription','尺寸',100,1,''),
('material','材料','materialDescription','材料',110,1,''),
('thickness','厚度','thicknessDescription','厚度',120,1,''),
('back','背模','backRequirements','背面',130,1,''),
('accessory','配件','accessoryRequirements','配件',140,1,''),
('accessory_count','配件数',NULL,NULL,150,1,''),
('accessory_position','配件位置',NULL,NULL,160,1,''),
('polishing','抛光','polishingRequirements','抛光',170,1,''),
('plating','电镀','platingRequirements','电镀',180,1,''),
('packaging_accessory','包装配件','accessoryRequirements','配件',190,1,''),
('instructions','说明','productionInstructions','说明',200,1,'');

-- 可编辑的演示词条，客户分类留空。
INSERT IGNORE INTO mes_order_dict_item(category_code,zh_name,en_name,aliases,group_name,sort_order,enabled,source,remark) VALUES
('urgent','常规','Normal','[]','',10,1,'演示',''),
('urgent','加急','Express','[]','',20,1,'演示',''),
('order_type','打样','Prototype','[]','',10,1,'演示',''),
('order_type','批量','Production','[]','',20,1,'演示',''),
('usage','圆形标牌','Round sign','[]','',10,1,'演示',''),
('usage','方形铭牌','Square nameplate','[]','',20,1,'演示',''),
('process','烤漆','Baked finish','[]','',10,1,'演示',''),
('process','仿珐琅','Imitation enamel','[]','',20,1,'演示',''),
('process','丝印','Screen printing','[]','',30,1,'演示',''),
('spare','按订单数量','Exact quantity','[]','',10,1,'演示',''),
('packaging','独立纸袋','Individual paper bag','[]','',10,1,'演示',''),
('packaging','纸盒','Carton','[]','',20,1,'演示',''),
('sales','演示业务组','Demo team','[]','',10,1,'演示',''),
('size','直径 32 mm','Diameter 32 mm','[]','',10,1,'演示',''),
('size','40 × 25 mm','40 by 25 mm','[]','',20,1,'演示',''),
('material','铁','Iron','[]','',10,1,'演示',''),
('material','铜','Copper','[]','',20,1,'演示',''),
('material','锌合金','Zinc alloy','[]','',30,1,'演示',''),
('thickness','1.2 mm','1.2 mm','[]','',10,1,'演示',''),
('thickness','2.0 mm','2.0 mm','[]','',20,1,'演示',''),
('back','平面','Flat back','[]','',10,1,'演示',''),
('back','拉丝','Brushed back','[]','',20,1,'演示',''),
('accessory','挂环','Hanging ring','[]','',10,1,'演示',''),
('accessory','背夹','Clip','[]','',20,1,'演示',''),
('accessory_count','一件','One piece','[]','',10,1,'演示',''),
('accessory_count','两件','Two pieces','[]','',20,1,'演示',''),
('accessory_position','居中','Center','[]','',10,1,'演示',''),
('accessory_position','上侧','Top','[]','',20,1,'演示',''),
('polishing','哑光','Matte','[]','',10,1,'演示',''),
('polishing','镜面','Mirror','[]','',20,1,'演示',''),
('plating','镀镍','Nickel','[]','',10,1,'演示',''),
('plating','镀铜','Copper plating','[]','',20,1,'演示',''),
('packaging_accessory','纸卡','Card','[]','',10,1,'演示',''),
('packaging_accessory','隔板','Divider','[]','',20,1,'演示',''),
('instructions','按已确认图纸制作','Use approved drawing','[]','',10,1,'演示',''),
('instructions','核对包装标签','Check package label','[]','',20,1,'演示','');

-- 权限种子（幂等；管理员角色由系统 *:*:* 覆盖，不自动分配给其他角色）
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT n.name,0,n.order_num,'F','0','0',n.perms,'migration',NOW()
FROM (
  SELECT '开单词典查询' AS name, 130 AS order_num, 'mes:order-dict:list' AS perms
  UNION ALL SELECT '开单词典新增',131,'mes:order-dict:add'
  UNION ALL SELECT '开单词典编辑',132,'mes:order-dict:edit'
  UNION ALL SELECT '开单词典删除',133,'mes:order-dict:remove'
  UNION ALL SELECT '开单词典导入',134,'mes:order-dict:import'
  UNION ALL SELECT '开单词典导出',135,'mes:order-dict:export'
) n
WHERE NOT EXISTS (SELECT 1 FROM sys_menu m WHERE m.perms=n.perms);
