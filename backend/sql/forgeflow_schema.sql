-- MySQL dump 10.13  Distrib 8.0.46, for macos15 (arm64)
-- FORGEFLOW MES structure-only bootstrap.
-- WARNING: This file drops and recreates tables. Run it only for a new, empty installation.
--
-- ------------------------------------------------------

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;

--
-- Target database is created and selected by the FORGEFLOW bootstrap tool.
--

--
-- Table structure for table `badge_public_token`
--

DROP TABLE IF EXISTS `badge_public_token`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `badge_public_token` (
  `token_id` bigint NOT NULL AUTO_INCREMENT COMMENT 'Token ID',
  `token` varchar(96) NOT NULL COMMENT 'Customer public access token',
  `workorder_id` bigint NOT NULL COMMENT 'Related pro_workorder ID',
  `card_id` bigint DEFAULT NULL COMMENT 'Optional related pro_card ID; null means whole order',
  `scope` varchar(32) DEFAULT 'ORDER' COMMENT 'ORDER or CARD',
  `is_active` char(1) DEFAULT 'Y' COMMENT 'Y enabled, N disabled',
  `expires_at` datetime DEFAULT NULL COMMENT 'Optional expiration time',
  `public_title` varchar(255) DEFAULT NULL COMMENT 'Customer-facing title',
  `public_status` varchar(64) DEFAULT NULL COMMENT 'Customer-facing status override',
  `eta_date` date DEFAULT NULL COMMENT 'Customer-facing estimated ship date',
  `logistics_no` varchar(128) DEFAULT NULL COMMENT 'Tracking number after shipment',
  `contact_name` varchar(128) DEFAULT NULL COMMENT 'Sales contact name',
  `contact_email` varchar(255) DEFAULT NULL COMMENT 'Sales contact email',
  `remark` varchar(500) DEFAULT '',
  `create_by` varchar(64) DEFAULT '',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  `update_by` varchar(64) DEFAULT '',
  `update_time` datetime DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`token_id`),
  UNIQUE KEY `uk_badge_public_token` (`token`),
  KEY `idx_badge_public_workorder` (`workorder_id`),
  KEY `idx_badge_public_card` (`card_id`),
  KEY `idx_badge_public_active_expire` (`is_active`,`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='Badge customer public progress tokens';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `badge_public_token`
--


--
-- Table structure for table `badge_user_department`
--

DROP TABLE IF EXISTS `badge_user_department`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `badge_user_department` (
  `user_id` bigint NOT NULL COMMENT 'MES user ID',
  `workshop_id` bigint NOT NULL COMMENT 'Production department ID',
  `primary_flag` char(1) NOT NULL DEFAULT 'N' COMMENT 'Primary department: Y/N',
  `create_by` varchar(64) DEFAULT '' COMMENT 'Created by',
  `create_time` datetime DEFAULT NULL COMMENT 'Created at',
  PRIMARY KEY (`user_id`,`workshop_id`),
  KEY `idx_badge_user_department_workshop` (`workshop_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='Mini program user production department authorization';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `badge_mini_binding`
--

DROP TABLE IF EXISTS `badge_mini_binding`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `badge_mini_binding` (
  `binding_id` bigint NOT NULL AUTO_INCREMENT COMMENT 'Binding ID',
  `user_id` bigint NOT NULL COMMENT 'MES user ID',
  `open_id` varchar(64) NOT NULL COMMENT 'WeChat mini program openid',
  `union_id` varchar(64) DEFAULT NULL COMMENT 'WeChat unionid',
  `status` char(1) NOT NULL DEFAULT '0' COMMENT '0 active, 1 disabled',
  `bind_time` datetime NOT NULL COMMENT 'Bound at',
  `last_login_time` datetime DEFAULT NULL COMMENT 'Last mini program login',
  `create_by` varchar(64) DEFAULT '' COMMENT 'Created by',
  `create_time` datetime DEFAULT NULL COMMENT 'Created at',
  `update_by` varchar(64) DEFAULT '' COMMENT 'Updated by',
  `update_time` datetime DEFAULT NULL COMMENT 'Updated at',
  PRIMARY KEY (`binding_id`),
  UNIQUE KEY `uk_badge_mini_binding_user` (`user_id`),
  UNIQUE KEY `uk_badge_mini_binding_openid` (`open_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='WeChat mini program user binding';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `badge_mini_bind_code`
--

DROP TABLE IF EXISTS `badge_mini_bind_code`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `badge_mini_bind_code` (
  `code_id` bigint NOT NULL AUTO_INCREMENT COMMENT 'Binding code ID',
  `user_id` bigint NOT NULL COMMENT 'MES user ID',
  `code_hash` char(64) NOT NULL COMMENT 'SHA-256 hash of one-time code',
  `status` char(1) NOT NULL DEFAULT '0' COMMENT '0 unused, 1 used, 2 invalid',
  `expire_time` datetime NOT NULL COMMENT 'Expires at',
  `used_time` datetime DEFAULT NULL COMMENT 'Used at',
  `create_by` varchar(64) DEFAULT '' COMMENT 'Created by',
  `create_time` datetime DEFAULT NULL COMMENT 'Created at',
  PRIMARY KEY (`code_id`),
  UNIQUE KEY `uk_badge_mini_bind_code_hash` (`code_hash`),
  KEY `idx_badge_mini_bind_code_user` (`user_id`,`status`,`expire_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='One-time mini program binding codes';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Table structure for table `cal_holiday`
--

DROP TABLE IF EXISTS `cal_holiday`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_holiday` (
  `holiday_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `the_day` datetime DEFAULT NULL COMMENT '日期',
  `holiday_type` varchar(64) DEFAULT NULL COMMENT '日期类型',
  `start_time` datetime DEFAULT NULL COMMENT '开始时间',
  `end_time` datetime DEFAULT NULL COMMENT '结束时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`holiday_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='节假日设置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_holiday`
--


--
-- Table structure for table `cal_plan`
--

DROP TABLE IF EXISTS `cal_plan`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_plan` (
  `plan_id` bigint NOT NULL AUTO_INCREMENT COMMENT '计划ID',
  `plan_code` varchar(64) NOT NULL COMMENT '计划编号',
  `plan_name` varchar(255) NOT NULL COMMENT '计划名称',
  `calendar_type` varchar(64) DEFAULT NULL COMMENT '班组类型',
  `start_date` datetime NOT NULL COMMENT '开始日期',
  `end_date` datetime NOT NULL COMMENT '结束日期',
  `shift_type` varchar(64) DEFAULT NULL COMMENT '轮班方式',
  `shift_method` varchar(64) DEFAULT NULL COMMENT '倒班方式',
  `shift_count` int DEFAULT NULL COMMENT '数',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`plan_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='排班计划表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_plan`
--


--
-- Table structure for table `cal_plan_team`
--

DROP TABLE IF EXISTS `cal_plan_team`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_plan_team` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `plan_id` bigint NOT NULL COMMENT '计划ID',
  `team_id` bigint NOT NULL COMMENT '班组ID',
  `team_code` varchar(64) DEFAULT NULL COMMENT '班组编号',
  `team_name` varchar(64) DEFAULT NULL COMMENT '班组名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='计划班组表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_plan_team`
--


--
-- Table structure for table `cal_shift`
--

DROP TABLE IF EXISTS `cal_shift`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_shift` (
  `shift_id` bigint NOT NULL AUTO_INCREMENT COMMENT '班次ID',
  `plan_id` bigint NOT NULL COMMENT '计划ID',
  `order_num` int NOT NULL COMMENT '序号',
  `shift_name` varchar(64) NOT NULL COMMENT '班次名称',
  `start_time` varchar(10) NOT NULL COMMENT '开始时间',
  `end_time` varchar(10) NOT NULL COMMENT '结束时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`shift_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='计划班次表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_shift`
--


--
-- Table structure for table `cal_team`
--

DROP TABLE IF EXISTS `cal_team`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_team` (
  `team_id` bigint NOT NULL AUTO_INCREMENT COMMENT '班组ID',
  `team_code` varchar(64) NOT NULL COMMENT '班组编号',
  `team_name` varchar(255) NOT NULL COMMENT '班组名称',
  `calendar_type` varchar(64) DEFAULT NULL COMMENT '班组类型',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`team_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='班组表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_team`
--


--
-- Table structure for table `cal_team_member`
--

DROP TABLE IF EXISTS `cal_team_member`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_team_member` (
  `member_id` bigint NOT NULL AUTO_INCREMENT COMMENT '班组成员ID',
  `team_id` bigint NOT NULL COMMENT '班组ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `user_name` varchar(64) NOT NULL COMMENT '用户名',
  `nick_name` varchar(64) DEFAULT NULL COMMENT '用户昵称',
  `tel` varchar(64) DEFAULT NULL COMMENT '电话',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='班组成员表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_team_member`
--


--
-- Table structure for table `cal_teamshift`
--

DROP TABLE IF EXISTS `cal_teamshift`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `cal_teamshift` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `the_day` varchar(64) NOT NULL COMMENT '日期',
  `team_id` bigint NOT NULL COMMENT '班组ID',
  `team_name` varchar(255) DEFAULT NULL COMMENT '班组名称',
  `shift_id` bigint NOT NULL COMMENT '班次ID',
  `shift_name` varchar(255) DEFAULT NULL COMMENT '班次名称',
  `order_num` int DEFAULT NULL COMMENT '序号',
  `plan_id` bigint DEFAULT NULL COMMENT '计划ID',
  `calendar_type` varchar(64) DEFAULT NULL COMMENT '班组类型',
  `shift_type` varchar(64) DEFAULT NULL COMMENT '轮班方式',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='班组排班表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `cal_teamshift`
--


--
-- Table structure for table `db_test`
--

DROP TABLE IF EXISTS `db_test`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `db_test` (
  `area_id` bigint NOT NULL AUTO_INCREMENT COMMENT '库位ID',
  `area_code` varchar(64) NOT NULL COMMENT '库位编码',
  `area_name` varchar(255) NOT NULL COMMENT '库位名称',
  `location_id` bigint NOT NULL COMMENT '库区ID',
  `area` double(8,2) DEFAULT NULL COMMENT '面积',
  `max_loa` double(8,2) DEFAULT NULL COMMENT '最大载重量',
  `position_x` int DEFAULT NULL COMMENT '库位位置X',
  `position_y` int DEFAULT NULL COMMENT '库位位置y',
  `position_z` int DEFAULT NULL COMMENT '库位位置z',
  `enable_flag` char(1) DEFAULT NULL COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`area_id`),
  UNIQUE KEY `area_code` (`area_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库位表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `db_test`
--


--
-- Table structure for table `dv_check_machinery`
--

DROP TABLE IF EXISTS `dv_check_machinery`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_check_machinery` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `plan_id` bigint NOT NULL COMMENT '计划ID',
  `machinery_id` bigint NOT NULL COMMENT '设备ID',
  `machinery_code` varchar(64) NOT NULL COMMENT '设备编码',
  `machinery_name` varchar(255) NOT NULL COMMENT '设备名称',
  `machinery_brand` varchar(255) DEFAULT NULL COMMENT '品牌',
  `machinery_spec` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='点检设备表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_check_machinery`
--


--
-- Table structure for table `dv_check_plan`
--

DROP TABLE IF EXISTS `dv_check_plan`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_check_plan` (
  `plan_id` bigint NOT NULL AUTO_INCREMENT COMMENT '计划ID',
  `plan_code` varchar(64) NOT NULL COMMENT '计划编码',
  `plan_name` varchar(255) DEFAULT NULL COMMENT '计划名称',
  `plan_type` varchar(64) NOT NULL COMMENT '计划类型',
  `start_date` datetime DEFAULT NULL COMMENT '开始日期',
  `end_date` datetime DEFAULT NULL COMMENT '结束日期',
  `cycle_type` varchar(64) DEFAULT NULL COMMENT '频率',
  `cycle_count` int DEFAULT NULL COMMENT '次数',
  `status` varchar(64) DEFAULT NULL COMMENT '状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`plan_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备点检保养计划头表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_check_plan`
--


--
-- Table structure for table `dv_check_record`
--

DROP TABLE IF EXISTS `dv_check_record`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_check_record` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '计划ID',
  `plan_id` bigint DEFAULT NULL COMMENT '计划ID',
  `plan_code` varchar(64) DEFAULT NULL COMMENT '计划编码',
  `plan_name` varchar(255) DEFAULT NULL COMMENT '计划名称',
  `plan_type` varchar(64) DEFAULT NULL COMMENT '计划类型',
  `machinery_id` bigint NOT NULL COMMENT '设备ID',
  `machinery_code` varchar(64) NOT NULL COMMENT '设备编码',
  `machinery_name` varchar(255) NOT NULL COMMENT '设备名称',
  `machinery_brand` varchar(255) DEFAULT NULL COMMENT '品牌',
  `machinery_spec` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `check_time` datetime NOT NULL COMMENT '点检时间',
  `user_id` bigint DEFAULT NULL COMMENT '点检人',
  `user_name` varchar(64) DEFAULT NULL COMMENT '点检人用户名',
  `nick_name` varchar(255) DEFAULT NULL COMMENT '点检人名称',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备点检记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_check_record`
--


--
-- Table structure for table `dv_check_record_line`
--

DROP TABLE IF EXISTS `dv_check_record_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_check_record_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '计划ID',
  `record_id` bigint NOT NULL COMMENT '计划ID',
  `subject_id` bigint NOT NULL COMMENT '项目ID',
  `subject_code` varchar(64) NOT NULL COMMENT '项目编码',
  `subject_name` varchar(255) DEFAULT NULL COMMENT '项目名称',
  `subject_type` varchar(64) DEFAULT NULL COMMENT '项目类型',
  `subject_content` varchar(500) NOT NULL COMMENT '项目内容',
  `subject_standard` varchar(255) DEFAULT NULL COMMENT '标准',
  `check_status` varchar(64) NOT NULL COMMENT '点检结果',
  `check_result` varchar(500) DEFAULT NULL COMMENT '异常描述',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备点检记录行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_check_record_line`
--


--
-- Table structure for table `dv_check_subject`
--

DROP TABLE IF EXISTS `dv_check_subject`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_check_subject` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `plan_id` bigint NOT NULL COMMENT '计划ID',
  `subject_id` bigint NOT NULL COMMENT '设备ID',
  `subject_code` varchar(64) NOT NULL COMMENT '项目编码',
  `subject_name` varchar(255) DEFAULT NULL COMMENT '项目名称',
  `subject_type` varchar(64) DEFAULT NULL COMMENT '项目类型',
  `subject_content` varchar(500) NOT NULL COMMENT '项目内容',
  `subject_standard` varchar(255) DEFAULT NULL COMMENT '标准',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='点检项目表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_check_subject`
--


--
-- Table structure for table `dv_machinery`
--

DROP TABLE IF EXISTS `dv_machinery`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_machinery` (
  `machinery_id` bigint NOT NULL AUTO_INCREMENT COMMENT '设备类型ID',
  `machinery_code` varchar(64) NOT NULL COMMENT '设备类型编码',
  `machinery_name` varchar(255) NOT NULL COMMENT '设备类型名称',
  `machinery_brand` varchar(255) DEFAULT NULL COMMENT '品牌',
  `machinery_spec` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `machinery_type_id` bigint NOT NULL COMMENT '设备类型ID',
  `machinery_type_code` varchar(64) DEFAULT NULL COMMENT '设备类型编码',
  `machinery_type_name` varchar(255) DEFAULT NULL COMMENT '设备类型名称',
  `workshop_id` bigint NOT NULL COMMENT '所属车间ID',
  `workshop_code` varchar(64) DEFAULT NULL COMMENT '所属车间编码',
  `workshop_name` varchar(255) DEFAULT NULL COMMENT '所属车间名称',
  `status` varchar(64) NOT NULL DEFAULT 'STOP' COMMENT '设备状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `last_mainten_time` datetime DEFAULT NULL COMMENT '最近保养时间',
  `last_check_time` datetime DEFAULT NULL COMMENT '最近点检时间',
  PRIMARY KEY (`machinery_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_machinery`
--


--
-- Table structure for table `dv_machinery_type`
--

DROP TABLE IF EXISTS `dv_machinery_type`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_machinery_type` (
  `machinery_type_id` bigint NOT NULL AUTO_INCREMENT COMMENT '设备类型ID',
  `machinery_type_code` varchar(64) NOT NULL COMMENT '设备类型编码',
  `machinery_type_name` varchar(255) NOT NULL COMMENT '设备类型名称',
  `parent_type_id` bigint DEFAULT '0' COMMENT '父类型ID',
  `ancestors` varchar(255) NOT NULL COMMENT '所有父节点ID',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`machinery_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备类型表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_machinery_type`
--


--
-- Table structure for table `dv_mainten_record`
--

DROP TABLE IF EXISTS `dv_mainten_record`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_mainten_record` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '计划ID',
  `plan_id` bigint DEFAULT NULL COMMENT '计划ID',
  `plan_code` varchar(64) DEFAULT NULL COMMENT '计划编码',
  `plan_name` varchar(255) DEFAULT NULL COMMENT '计划名称',
  `plan_type` varchar(64) DEFAULT NULL COMMENT '计划类型',
  `machinery_id` bigint NOT NULL COMMENT '设备ID',
  `machinery_code` varchar(64) NOT NULL COMMENT '设备编码',
  `machinery_name` varchar(255) NOT NULL COMMENT '设备名称',
  `machinery_brand` varchar(255) DEFAULT NULL COMMENT '品牌',
  `machinery_spec` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `mainten_time` datetime NOT NULL COMMENT '保养时间',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` varchar(128) DEFAULT NULL COMMENT '昵称',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备保养记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_mainten_record`
--


--
-- Table structure for table `dv_mainten_record_line`
--

DROP TABLE IF EXISTS `dv_mainten_record_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_mainten_record_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '计划ID',
  `record_id` bigint NOT NULL COMMENT '计划ID',
  `subject_id` bigint NOT NULL COMMENT '项目ID',
  `subject_code` varchar(64) NOT NULL COMMENT '项目编码',
  `subject_name` varchar(255) DEFAULT NULL COMMENT '项目名称',
  `subject_type` varchar(64) DEFAULT NULL COMMENT '项目类型',
  `subject_content` varchar(500) NOT NULL COMMENT '项目内容',
  `subject_standard` varchar(255) DEFAULT NULL COMMENT '标准',
  `mainten_status` varchar(64) NOT NULL COMMENT '保养结果',
  `mainten_result` varchar(500) DEFAULT NULL COMMENT '异常描述',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备保养记录行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_mainten_record_line`
--


--
-- Table structure for table `dv_repair`
--

DROP TABLE IF EXISTS `dv_repair`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_repair` (
  `repair_id` bigint NOT NULL AUTO_INCREMENT COMMENT '维修单ID',
  `repair_code` varchar(64) NOT NULL COMMENT '维修单编号',
  `repair_name` varchar(255) DEFAULT NULL COMMENT '维修单名称',
  `machinery_id` bigint NOT NULL COMMENT '设备ID',
  `machinery_code` varchar(64) NOT NULL COMMENT '设备编码',
  `machinery_name` varchar(255) NOT NULL COMMENT '设备名称',
  `machinery_brand` varchar(255) DEFAULT NULL COMMENT '品牌',
  `machinery_spec` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `machinery_type_id` bigint DEFAULT NULL COMMENT '设备类型ID',
  `require_date` datetime DEFAULT NULL COMMENT '报修日期',
  `finish_date` datetime DEFAULT NULL COMMENT '维修完成日期',
  `confirm_date` datetime DEFAULT NULL COMMENT '验收日期',
  `repair_result` varchar(64) DEFAULT NULL COMMENT '维修结果',
  `accepted_id` bigint DEFAULT NULL COMMENT '维修人员ID',
  `accepted_name` varchar(64) DEFAULT NULL COMMENT '维修人员用户名',
  `accepted_by` varchar(64) DEFAULT NULL COMMENT '维修人员名称',
  `confirm_id` bigint DEFAULT NULL COMMENT '验收人员ID',
  `confirm_name` varchar(64) DEFAULT NULL COMMENT '验收人员用户名',
  `confirm_by` varchar(64) DEFAULT NULL COMMENT '验收人员名称',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`repair_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备维修单';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_repair`
--


--
-- Table structure for table `dv_repair_line`
--

DROP TABLE IF EXISTS `dv_repair_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_repair_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `repair_id` bigint NOT NULL COMMENT '维修单ID',
  `subject_id` bigint DEFAULT NULL COMMENT '项目ID',
  `subject_code` varchar(64) DEFAULT NULL COMMENT '项目编码',
  `subject_name` varchar(255) DEFAULT NULL COMMENT '项目名称',
  `subject_type` varchar(64) DEFAULT NULL COMMENT '项目类型',
  `subject_content` varchar(500) DEFAULT NULL COMMENT '项目内容',
  `subject_standard` varchar(255) DEFAULT NULL COMMENT '标准',
  `malfunction` varchar(500) NOT NULL COMMENT '故障描述',
  `malfunction_url` varchar(255) DEFAULT NULL COMMENT '故障描述资源',
  `repair_des` varchar(500) DEFAULT NULL COMMENT '维修情况',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备维修单行';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_repair_line`
--


--
-- Table structure for table `dv_subject`
--

DROP TABLE IF EXISTS `dv_subject`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dv_subject` (
  `subject_id` bigint NOT NULL AUTO_INCREMENT COMMENT '项目ID',
  `subject_code` varchar(64) NOT NULL COMMENT '项目编码',
  `subject_name` varchar(255) NOT NULL COMMENT '项目名称',
  `subject_type` varchar(64) DEFAULT '0' COMMENT '项目类型',
  `subject_content` varchar(500) NOT NULL COMMENT '项目内容',
  `subject_standard` varchar(255) DEFAULT NULL COMMENT '标准',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`subject_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备点检保养项目表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `dv_subject`
--


--
-- Table structure for table `gen_table`
--

DROP TABLE IF EXISTS `gen_table`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `gen_table` (
  `table_id` bigint NOT NULL AUTO_INCREMENT COMMENT '编号',
  `table_name` varchar(200) DEFAULT '' COMMENT '表名称',
  `table_comment` varchar(500) DEFAULT '' COMMENT '表描述',
  `sub_table_name` varchar(64) DEFAULT NULL COMMENT '关联子表的表名',
  `sub_table_fk_name` varchar(64) DEFAULT NULL COMMENT '子表关联的外键名',
  `class_name` varchar(100) DEFAULT '' COMMENT '实体类名称',
  `tpl_category` varchar(200) DEFAULT 'crud' COMMENT '使用的模板（crud单表操作 tree树表操作）',
  `package_name` varchar(100) DEFAULT NULL COMMENT '生成包路径',
  `module_name` varchar(30) DEFAULT NULL COMMENT '生成模块名',
  `business_name` varchar(30) DEFAULT NULL COMMENT '生成业务名',
  `function_name` varchar(50) DEFAULT NULL COMMENT '生成功能名',
  `function_author` varchar(50) DEFAULT NULL COMMENT '生成功能作者',
  `gen_type` char(1) DEFAULT '0' COMMENT '生成代码方式（0zip压缩包 1自定义路径）',
  `gen_path` varchar(200) DEFAULT '/' COMMENT '生成路径（不填默认项目路径）',
  `options` varchar(1000) DEFAULT NULL COMMENT '其它生成选项',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`table_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='代码生成业务表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `gen_table`
--


--
-- Table structure for table `gen_table_column`
--

DROP TABLE IF EXISTS `gen_table_column`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `gen_table_column` (
  `column_id` bigint NOT NULL AUTO_INCREMENT COMMENT '编号',
  `table_id` varchar(64) DEFAULT NULL COMMENT '归属表编号',
  `column_name` varchar(200) DEFAULT NULL COMMENT '列名称',
  `column_comment` varchar(500) DEFAULT NULL COMMENT '列描述',
  `column_type` varchar(100) DEFAULT NULL COMMENT '列类型',
  `java_type` varchar(500) DEFAULT NULL COMMENT 'JAVA类型',
  `java_field` varchar(200) DEFAULT NULL COMMENT 'JAVA字段名',
  `is_pk` char(1) DEFAULT NULL COMMENT '是否主键（1是）',
  `is_increment` char(1) DEFAULT NULL COMMENT '是否自增（1是）',
  `is_required` char(1) DEFAULT NULL COMMENT '是否必填（1是）',
  `is_insert` char(1) DEFAULT NULL COMMENT '是否为插入字段（1是）',
  `is_edit` char(1) DEFAULT NULL COMMENT '是否编辑字段（1是）',
  `is_list` char(1) DEFAULT NULL COMMENT '是否列表字段（1是）',
  `is_query` char(1) DEFAULT NULL COMMENT '是否查询字段（1是）',
  `query_type` varchar(200) DEFAULT 'EQ' COMMENT '查询方式（等于、不等于、大于、小于、范围）',
  `html_type` varchar(200) DEFAULT NULL COMMENT '显示类型（文本框、文本域、下拉框、复选框、单选框、日期控件）',
  `dict_type` varchar(200) DEFAULT '' COMMENT '字典类型',
  `sort` int DEFAULT NULL COMMENT '排序',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`column_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='代码生成业务表字段';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `gen_table_column`
--


--
-- Table structure for table `iot_device`
--

DROP TABLE IF EXISTS `iot_device`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `iot_device` (
  `device_id` bigint NOT NULL AUTO_INCREMENT COMMENT '设备ID',
  `device_code` varchar(64) NOT NULL COMMENT '设备编码',
  `device_name` varchar(255) NOT NULL COMMENT '设备名称',
  `device_type_id` bigint DEFAULT NULL COMMENT '设备类型ID',
  `pic_url` varchar(255) DEFAULT NULL COMMENT '图片地址',
  `con_protocol` varchar(64) NOT NULL DEFAULT 'MQTT' COMMENT '接入协议',
  `com_protocol` varchar(64) DEFAULT NULL COMMENT '通讯协议',
  `location` varchar(255) DEFAULT NULL COMMENT '位置',
  `groupcode` varchar(255) DEFAULT NULL COMMENT '分组',
  `topic` varchar(255) DEFAULT NULL COMMENT '数据订阅主题',
  `enable_flag` char(1) DEFAULT 'N' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`device_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数采设备表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `iot_device`
--


--
-- Table structure for table `iot_device_property`
--

DROP TABLE IF EXISTS `iot_device_property`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `iot_device_property` (
  `property_id` bigint NOT NULL AUTO_INCREMENT COMMENT '属性ID',
  `property_code` varchar(64) NOT NULL COMMENT '属性编码',
  `property_name` varchar(255) NOT NULL COMMENT '属性名称',
  `device_id` bigint NOT NULL COMMENT '设备ID',
  `value_type` varchar(64) NOT NULL COMMENT '数据类型',
  `json_key` varchar(64) DEFAULT NULL COMMENT 'json_key',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数采设备属性表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `iot_device_property`
--


--
-- Table structure for table `iot_device_stproperty`
--

DROP TABLE IF EXISTS `iot_device_stproperty`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `iot_device_stproperty` (
  `property_id` bigint NOT NULL AUTO_INCREMENT COMMENT '属性ID',
  `property_code` varchar(64) NOT NULL COMMENT '属性编码',
  `property_name` varchar(255) NOT NULL COMMENT '属性名称',
  `source_property_id` bigint NOT NULL COMMENT '源属性ID',
  `source_property_code` varchar(64) NOT NULL COMMENT '源属性编码',
  `source_property_name` varchar(255) NOT NULL COMMENT '源属性名称',
  `method_code` varchar(128) NOT NULL COMMENT '流计算函数代码',
  `method_name` varchar(255) NOT NULL COMMENT '流计算函数名称',
  `stparams` varchar(255) NOT NULL COMMENT '流计算参数',
  `device_id` bigint NOT NULL COMMENT '设备ID',
  `value_type` varchar(64) NOT NULL COMMENT '数据类型',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数采设备流计算属性表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `iot_device_stproperty`
--


--
-- Table structure for table `iot_model`
--

DROP TABLE IF EXISTS `iot_model`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `iot_model` (
  `model_id` bigint NOT NULL AUTO_INCREMENT COMMENT '模型ID',
  `model_code` varchar(64) NOT NULL COMMENT '模型编码',
  `model_name` varchar(255) NOT NULL COMMENT '模型名称',
  `pic_url` varchar(255) DEFAULT NULL COMMENT '图片地址',
  `con_protocol` varchar(64) NOT NULL DEFAULT 'MQTT' COMMENT '接入协议',
  `com_protocol` varchar(64) DEFAULT NULL COMMENT '通讯协议',
  `enable_flag` char(1) DEFAULT 'N' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`model_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备模型表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `iot_model`
--


--
-- Table structure for table `iot_model_property`
--

DROP TABLE IF EXISTS `iot_model_property`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `iot_model_property` (
  `property_id` bigint NOT NULL AUTO_INCREMENT COMMENT '属性ID',
  `property_code` varchar(64) NOT NULL COMMENT '属性编码',
  `property_name` varchar(255) NOT NULL COMMENT '属性名称',
  `model_id` bigint NOT NULL COMMENT '模型ID',
  `value_type` varchar(64) NOT NULL COMMENT '数据类型',
  `json_key` varchar(64) DEFAULT NULL COMMENT 'json_key',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备模型属性表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `iot_model_property`
--


--
-- Table structure for table `iot_model_stproperty`
--

DROP TABLE IF EXISTS `iot_model_stproperty`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `iot_model_stproperty` (
  `property_id` bigint NOT NULL AUTO_INCREMENT COMMENT '属性ID',
  `property_code` varchar(64) NOT NULL COMMENT '属性编码',
  `property_name` varchar(255) NOT NULL COMMENT '属性名称',
  `source_property_id` bigint NOT NULL COMMENT '源属性ID',
  `source_property_code` varchar(64) NOT NULL COMMENT '源属性编码',
  `source_property_name` varchar(255) NOT NULL COMMENT '源属性名称',
  `method_code` varchar(128) NOT NULL COMMENT '流计算函数代码',
  `method_name` varchar(255) NOT NULL COMMENT '流计算函数名称',
  `stparams` varchar(255) NOT NULL COMMENT '流计算参数',
  `model_id` bigint NOT NULL COMMENT '模型ID',
  `value_type` varchar(64) NOT NULL COMMENT '数据类型',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备模型流计算属性表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `iot_model_stproperty`
--


--
-- Table structure for table `md_client`
--

DROP TABLE IF EXISTS `md_client`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_client` (
  `client_id` bigint NOT NULL AUTO_INCREMENT COMMENT '客户ID',
  `client_code` varchar(64) NOT NULL COMMENT '客户编码',
  `client_name` varchar(255) NOT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `client_en` varchar(255) DEFAULT NULL COMMENT '客户英文名称',
  `client_des` varchar(500) DEFAULT NULL COMMENT '客户简介',
  `client_logo` varchar(255) DEFAULT NULL COMMENT '客户LOGO地址',
  `client_type` varchar(64) DEFAULT 'ENTERPRISE' COMMENT '客户类型',
  `address` varchar(500) DEFAULT NULL COMMENT '客户地址',
  `website` varchar(255) DEFAULT NULL COMMENT '客户官网地址',
  `email` varchar(255) DEFAULT NULL COMMENT '客户邮箱地址',
  `tel` varchar(64) DEFAULT NULL COMMENT '客户电话',
  `contact1` varchar(64) DEFAULT NULL COMMENT '联系人1',
  `contact1_tel` varchar(64) DEFAULT NULL COMMENT '联系人1-电话',
  `contact1_email` varchar(255) DEFAULT NULL COMMENT '联系人1-邮箱',
  `contact2` varchar(64) DEFAULT NULL COMMENT '联系人2',
  `contact2_tel` varchar(64) DEFAULT NULL COMMENT '联系人2-电话',
  `contact2_email` varchar(255) DEFAULT NULL COMMENT '联系人2-邮箱',
  `credit_code` varchar(64) DEFAULT NULL COMMENT '统一社会信用代码',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`client_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='客户表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_client`
--


--
-- Table structure for table `md_item`
--

DROP TABLE IF EXISTS `md_item`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_item` (
  `item_id` bigint NOT NULL AUTO_INCREMENT COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `item_or_product` varchar(20) NOT NULL COMMENT '产品物料标识',
  `item_type_id` bigint DEFAULT '0' COMMENT '物料类型ID',
  `item_type_code` varchar(64) DEFAULT '' COMMENT '物料类型编码',
  `item_type_name` varchar(255) DEFAULT '' COMMENT '物料类型名称',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `safe_stock_flag` char(1) NOT NULL DEFAULT 'N' COMMENT '是否设置安全库存',
  `min_stock` double(12,4) DEFAULT '0.0000' COMMENT '最低库存量',
  `max_stock` double(12,4) DEFAULT '0.0000' COMMENT '最大库存量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(64) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `high_value` char(1) NOT NULL DEFAULT 'N',
  `unit_name` varchar(64) DEFAULT NULL,
  `batch_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否批次管理',
  PRIMARY KEY (`item_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料产品表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_item`
--


--
-- Table structure for table `md_item_batch_config`
--

DROP TABLE IF EXISTS `md_item_batch_config`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_item_batch_config` (
  `config_id` bigint NOT NULL AUTO_INCREMENT COMMENT '批次ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `produce_date_flag` char(1) DEFAULT NULL COMMENT '生产日期',
  `expire_date_flag` char(1) DEFAULT NULL COMMENT '有效期',
  `recpt_date_flag` char(1) DEFAULT NULL COMMENT '入库日期',
  `vendor_flag` char(1) DEFAULT NULL COMMENT '供应商',
  `client_flag` char(1) DEFAULT NULL COMMENT '客户',
  `co_code_flag` char(1) DEFAULT NULL COMMENT '销售订单编号',
  `po_code_flag` char(1) DEFAULT NULL COMMENT '采购订单编号',
  `workorder_flag` char(1) DEFAULT NULL COMMENT '生产工单',
  `task_flag` char(1) DEFAULT NULL COMMENT '生产任务',
  `workstation_flag` char(1) DEFAULT NULL COMMENT '工作站',
  `tool_flag` char(1) DEFAULT NULL COMMENT '工具',
  `mold_flag` char(1) DEFAULT NULL COMMENT '模具',
  `lot_number_flag` char(1) DEFAULT NULL COMMENT '生产批号',
  `quality_status_flag` char(1) DEFAULT NULL COMMENT '质量状态',
  `enable_flag` char(1) DEFAULT NULL COMMENT '生效状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`config_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料批次属性配置表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_item_batch_config`
--


--
-- Table structure for table `md_item_type`
--

DROP TABLE IF EXISTS `md_item_type`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_item_type` (
  `item_type_id` bigint NOT NULL AUTO_INCREMENT COMMENT '产品物料类型ID',
  `item_type_code` varchar(64) NOT NULL COMMENT '产品物料类型编码',
  `item_type_name` varchar(255) NOT NULL COMMENT '产品物料类型名称',
  `parent_type_id` bigint NOT NULL DEFAULT '0' COMMENT '父类型ID',
  `ancestors` varchar(255) NOT NULL COMMENT '所有层级父节点',
  `item_or_product` varchar(20) NOT NULL COMMENT '产品物料标识',
  `order_num` int DEFAULT '1' COMMENT '排列顺序',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`item_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料产品分类表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_item_type`
--


--
-- Table structure for table `md_product_bom`
--

DROP TABLE IF EXISTS `md_product_bom`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_product_bom` (
  `bom_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `item_id` bigint NOT NULL COMMENT '物料产品ID',
  `bom_item_id` bigint NOT NULL COMMENT 'BOM物料ID',
  `bom_item_code` varchar(64) NOT NULL COMMENT 'BOM物料编码',
  `bom_item_name` varchar(255) NOT NULL COMMENT 'BOM物料名称',
  `bom_item_spec` varchar(500) DEFAULT NULL COMMENT 'BOM物料规格',
  `unit_of_measure` varchar(64) NOT NULL COMMENT 'BOM物料单位',
  `item_or_product` varchar(20) NOT NULL COMMENT '产品物料标识',
  `quantity` double(12,4) NOT NULL DEFAULT '0.0000' COMMENT '物料使用比例',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `unit_name` varchar(64) DEFAULT NULL COMMENT 'BOM物料单位名称',
  PRIMARY KEY (`bom_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品BOM关系表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_product_bom`
--


--
-- Table structure for table `md_product_sip`
--

DROP TABLE IF EXISTS `md_product_sip`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_product_sip` (
  `sip_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `item_id` bigint NOT NULL COMMENT '物料产品ID',
  `order_num` int DEFAULT NULL COMMENT '排列顺序',
  `process_id` bigint DEFAULT NULL COMMENT '对应的工序',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `sip_title` varchar(255) DEFAULT NULL COMMENT '标题',
  `sip_description` varchar(500) DEFAULT NULL COMMENT '详细描述',
  `sip_url` varchar(255) DEFAULT NULL COMMENT '图片地址',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`sip_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品SIP表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_product_sip`
--


--
-- Table structure for table `md_product_sop`
--

DROP TABLE IF EXISTS `md_product_sop`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_product_sop` (
  `sop_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `item_id` bigint NOT NULL COMMENT '物料产品ID',
  `order_num` int DEFAULT NULL COMMENT '排列顺序',
  `process_id` bigint DEFAULT NULL COMMENT '对应的工序',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `sop_title` varchar(255) DEFAULT NULL COMMENT '标题',
  `sop_description` varchar(500) DEFAULT NULL COMMENT '详细描述',
  `sop_url` varchar(255) DEFAULT NULL COMMENT '图片地址',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`sop_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品SOP表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_product_sop`
--


--
-- Table structure for table `md_produt_sop`
--

DROP TABLE IF EXISTS `md_produt_sop`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_produt_sop` (
  `sop_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `item_id` bigint NOT NULL COMMENT '物料产品ID',
  `order_num` int DEFAULT NULL COMMENT '排列顺序',
  `process_id` bigint DEFAULT NULL COMMENT '对应的工序',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `sop_title` varchar(255) DEFAULT NULL COMMENT '标题',
  `sop_description` varchar(500) DEFAULT NULL COMMENT '详细描述',
  `sop_url` varchar(255) DEFAULT NULL COMMENT '图片地址',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`sop_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品SOP表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_produt_sop`
--


--
-- Table structure for table `md_unit_measure`
--

DROP TABLE IF EXISTS `md_unit_measure`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_unit_measure` (
  `measure_id` bigint NOT NULL AUTO_INCREMENT COMMENT '单位ID',
  `measure_code` varchar(64) NOT NULL COMMENT '单位编码',
  `measure_name` varchar(255) NOT NULL COMMENT '单位名称',
  `primary_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否是主单位',
  `primary_id` bigint DEFAULT NULL COMMENT '主单位ID',
  `change_rate` double(12,4) DEFAULT NULL COMMENT '与主单位换算比例',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`measure_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='单位表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_unit_measure`
--


--
-- Table structure for table `md_vendor`
--

DROP TABLE IF EXISTS `md_vendor`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_vendor` (
  `vendor_id` bigint NOT NULL AUTO_INCREMENT COMMENT '供应商ID',
  `vendor_code` varchar(64) NOT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) NOT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `vendor_en` varchar(255) DEFAULT NULL COMMENT '供应商英文名称',
  `vendor_des` varchar(500) DEFAULT NULL COMMENT '供应商简介',
  `vendor_logo` varchar(255) DEFAULT NULL COMMENT '供应商LOGO地址',
  `vendor_level` varchar(64) DEFAULT NULL COMMENT '供应商等级',
  `vendor_score` int DEFAULT NULL COMMENT '供应商评分',
  `address` varchar(500) DEFAULT NULL COMMENT '供应商地址',
  `website` varchar(255) DEFAULT NULL COMMENT '供应商官网地址',
  `email` varchar(255) DEFAULT NULL COMMENT '供应商邮箱地址',
  `tel` varchar(64) DEFAULT NULL COMMENT '供应商电话',
  `contact1` varchar(64) DEFAULT NULL COMMENT '联系人1',
  `contact1_tel` varchar(64) DEFAULT NULL COMMENT '联系人1-电话',
  `contact1_email` varchar(255) DEFAULT NULL COMMENT '联系人1-邮箱',
  `contact2` varchar(64) DEFAULT NULL COMMENT '联系人2',
  `contact2_tel` varchar(64) DEFAULT NULL COMMENT '联系人2-电话',
  `contact2_email` varchar(255) DEFAULT NULL COMMENT '联系人2-邮箱',
  `credit_code` varchar(64) DEFAULT NULL COMMENT '统一社会信用代码',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`vendor_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='供应商表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_vendor`
--


--
-- Table structure for table `md_workshop`
--

DROP TABLE IF EXISTS `md_workshop`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_workshop` (
  `workshop_id` bigint NOT NULL AUTO_INCREMENT COMMENT '车间ID',
  `workshop_code` varchar(64) NOT NULL COMMENT '车间编码',
  `workshop_name` varchar(255) NOT NULL COMMENT '车间名称',
  `area` double(12,2) DEFAULT NULL COMMENT '面积',
  `charge` varchar(64) DEFAULT NULL COMMENT '负责人',
  `charge_id` bigint DEFAULT NULL COMMENT '负责人id',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '生产部门排序号',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`workshop_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产部门表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_workshop`
--


--
-- Table structure for table `md_workstation`
--

DROP TABLE IF EXISTS `md_workstation`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_workstation` (
  `workstation_id` bigint NOT NULL AUTO_INCREMENT COMMENT '工作站ID',
  `workstation_code` varchar(64) NOT NULL COMMENT '工作站编码',
  `workstation_name` varchar(255) NOT NULL COMMENT '工作站名称',
  `workstation_address` varchar(255) DEFAULT NULL COMMENT '工作站地点',
  `workshop_id` bigint DEFAULT NULL COMMENT '所在车间ID',
  `workshop_code` varchar(64) DEFAULT NULL COMMENT '所在车间编码',
  `workshop_name` varchar(255) DEFAULT NULL COMMENT '所在车间名称',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编码',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `warehouse_id` bigint NOT NULL COMMENT '线边库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '线边库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '线边库名称',
  `location_id` bigint NOT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint NOT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`workstation_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作站表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_workstation`
--


--
-- Table structure for table `md_workstation_machine`
--

DROP TABLE IF EXISTS `md_workstation_machine`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_workstation_machine` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `machinery_id` bigint NOT NULL COMMENT '设备ID',
  `machinery_code` varchar(64) DEFAULT NULL COMMENT '设备编码',
  `machinery_name` varchar(255) DEFAULT NULL COMMENT '设备名称',
  `quantity` int DEFAULT '1' COMMENT '数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备资源表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_workstation_machine`
--


--
-- Table structure for table `md_workstation_tool`
--

DROP TABLE IF EXISTS `md_workstation_tool`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_workstation_tool` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `tool_type_id` bigint NOT NULL COMMENT '工装夹具类型ID',
  `tool_type_code` varchar(64) DEFAULT NULL COMMENT '类型编码',
  `tool_type_name` varchar(255) DEFAULT NULL COMMENT '类型名称',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工装夹具资源表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_workstation_tool`
--


--
-- Table structure for table `md_workstation_worker`
--

DROP TABLE IF EXISTS `md_workstation_worker`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `md_workstation_worker` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `post_id` bigint NOT NULL COMMENT '岗位ID',
  `post_code` varchar(64) DEFAULT NULL COMMENT '岗位编码',
  `post_name` varchar(255) DEFAULT NULL COMMENT '岗位名称',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='人力资源表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `md_workstation_worker`
--


--
-- Table structure for table `print_client`
--

DROP TABLE IF EXISTS `print_client`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `print_client` (
  `client_id` bigint NOT NULL AUTO_INCREMENT COMMENT '打印机_客户端ID',
  `client_code` varchar(64) NOT NULL COMMENT '打印机_客户端编号',
  `client_name` varchar(255) NOT NULL COMMENT '打印机_客户端名称',
  `client_ip` varchar(64) DEFAULT NULL COMMENT '打印客户端IP',
  `client_port` int DEFAULT NULL COMMENT '打印客户端端口',
  `status` varchar(64) DEFAULT 'READY' COMMENT '打印机客户端状态',
  `client_token` varchar(255) DEFAULT NULL COMMENT '打印机客户端连接token',
  `workshop_id` bigint DEFAULT NULL COMMENT '车间id',
  `workshop_code` varchar(64) DEFAULT NULL COMMENT '车间编码',
  `workshop_name` varchar(255) DEFAULT NULL COMMENT '车间名称',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站id',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编码',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`client_id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='打印机客户端配置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `print_client`
--


--
-- Table structure for table `print_printer_config`
--

DROP TABLE IF EXISTS `print_printer_config`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `print_printer_config` (
  `printer_id` bigint NOT NULL AUTO_INCREMENT COMMENT '打印机ID',
  `client_id` bigint DEFAULT NULL COMMENT '客户端id',
  `printer_code` varchar(64) NOT NULL COMMENT '打印机编号',
  `printer_type` varchar(64) DEFAULT 'LABEL' COMMENT '打印机类型',
  `printer_name` varchar(255) NOT NULL COMMENT '打印机名称',
  `brand` varchar(64) DEFAULT NULL COMMENT '品牌',
  `printer_model` varchar(64) DEFAULT NULL COMMENT '型号',
  `connection_type` varchar(64) DEFAULT NULL COMMENT '连接类型',
  `printer_url` varchar(255) DEFAULT NULL COMMENT '图片URL',
  `printer_ip` varchar(64) DEFAULT NULL COMMENT '打印机IP',
  `printer_port` int DEFAULT NULL COMMENT '打印机端口',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '启用状态',
  `status` varchar(64) DEFAULT 'READY' COMMENT '打印机状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `default_flag` char(5) DEFAULT NULL COMMENT '是否为默认打印机',
  PRIMARY KEY (`printer_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='打印机配置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `print_printer_config`
--


--
-- Table structure for table `print_template`
--

DROP TABLE IF EXISTS `print_template`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `print_template` (
  `template_id` bigint NOT NULL AUTO_INCREMENT COMMENT '模板ID',
  `template_code` varchar(64) NOT NULL COMMENT '模板编号',
  `template_name` varchar(255) DEFAULT NULL COMMENT '模板名称',
  `template_type` varchar(64) NOT NULL COMMENT '模板类型',
  `template_json` json DEFAULT NULL COMMENT '模板内容',
  `paper_type` varchar(64) DEFAULT 'A4' COMMENT '纸张类型',
  `template_width` int DEFAULT NULL COMMENT '模板宽度',
  `template_height` int DEFAULT NULL COMMENT '模板高度',
  `is_default` char(1) DEFAULT 'Y' COMMENT '是否默认',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '启用状态',
  `template_pic` varchar(255) DEFAULT NULL COMMENT '缩略图',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`template_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='打印模板配置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `print_template`
--


--
-- Table structure for table `pro_andon_config`
--

DROP TABLE IF EXISTS `pro_andon_config`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_andon_config` (
  `config_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `andon_reason` varchar(500) NOT NULL COMMENT '呼叫原因',
  `andon_level` varchar(64) NOT NULL COMMENT '级别',
  `handler_role_id` bigint DEFAULT NULL COMMENT '处置人角色ID',
  `handler_role_name` varchar(128) DEFAULT NULL COMMENT '处置人角色名称',
  `handler_user_id` bigint DEFAULT NULL COMMENT '处置人',
  `handler_user_name` varchar(64) DEFAULT NULL COMMENT '处置人用户名',
  `handler_nick_name` varchar(64) DEFAULT NULL COMMENT '处置人名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`config_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='安灯呼叫配置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_andon_config`
--


--
-- Table structure for table `pro_andon_record`
--

DROP TABLE IF EXISTS `pro_andon_record`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_andon_record` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(125) DEFAULT NULL COMMENT '工作站名称',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` varchar(125) DEFAULT NULL COMMENT '名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `andon_reason` varchar(500) NOT NULL COMMENT '呼叫原因',
  `andon_level` varchar(64) DEFAULT 'LEVEL3' COMMENT '级别',
  `handle_time` datetime DEFAULT NULL COMMENT '处置时间',
  `handler_user_id` bigint DEFAULT NULL COMMENT '处置人',
  `handler_user_name` varchar(64) DEFAULT NULL COMMENT '处置人用户名',
  `handler_nick_name` varchar(64) DEFAULT NULL COMMENT '处置人名称',
  `status` varchar(64) DEFAULT 'ACTIVE' COMMENT '处置状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='安灯呼叫记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_andon_record`
--


--
-- Table structure for table `pro_card`
--

DROP TABLE IF EXISTS `pro_card`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_card` (
  `card_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流转卡ID',
  `card_code` varchar(64) DEFAULT NULL COMMENT '流转卡编号',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `batch_code` varchar(64) DEFAULT NULL COMMENT '批次号',
  `item_id` bigint DEFAULT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `barcode_url` varchar(255) DEFAULT NULL COMMENT '赋码地址',
  `quantity_transfered` double(12,2) DEFAULT NULL COMMENT '流转数量',
  `status` varchar(64) DEFAULT NULL COMMENT '流转卡状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`card_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='流转卡表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_card`
--


--
-- Table structure for table `pro_card_process`
--

DROP TABLE IF EXISTS `pro_card_process`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_card_process` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水ID',
  `card_id` bigint NOT NULL COMMENT '流转卡ID',
  `card_code` varchar(64) DEFAULT NULL COMMENT '流转卡编号',
  `seq_num` int DEFAULT '1' COMMENT '序号',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `input_time` datetime DEFAULT NULL COMMENT '进入工序时间',
  `output_time` datetime DEFAULT NULL COMMENT '出工序时间',
  `quantity_input` double(12,2) DEFAULT NULL COMMENT '投入数量',
  `quantity_output` double(12,2) DEFAULT NULL COMMENT '产出数量',
  `quantity_unquanlify` double(12,2) DEFAULT NULL COMMENT '不合格品数量',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(125) DEFAULT NULL COMMENT '工作站名称',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` varchar(125) DEFAULT NULL COMMENT '名称',
  `ipqc_id` bigint DEFAULT NULL COMMENT '过程检验单ID',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工序流转卡-工序信息表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_card_process`
--


--
-- Table structure for table `pro_feedback`
--

DROP TABLE IF EXISTS `pro_feedback`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_feedback` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `feedback_type` varchar(64) NOT NULL COMMENT '报工类型',
  `feedback_code` varchar(64) DEFAULT NULL COMMENT '报工单编号',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `workorder_id` bigint NOT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `route_id` bigint NOT NULL COMMENT '工艺流程ID',
  `route_code` varchar(64) DEFAULT NULL COMMENT '工艺流程编号',
  `process_id` bigint NOT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编码',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `task_id` bigint DEFAULT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '生产任务编号',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `expire_date` datetime DEFAULT NULL COMMENT '过期日期',
  `lot_number` varchar(128) DEFAULT NULL COMMENT '生产批号',
  `quantity` double(14,2) DEFAULT NULL COMMENT '排产数量',
  `quantity_feedback` double(14,2) DEFAULT NULL COMMENT '本次报工数量',
  `quantity_qualified` double(14,2) DEFAULT NULL COMMENT '合格品数量',
  `quantity_unquanlified` double(14,2) DEFAULT NULL COMMENT '不良品数量',
  `quantity_uncheck` double(14,2) DEFAULT NULL COMMENT '待检测数量',
  `quantity_labor_scrap` double(14,2) DEFAULT NULL COMMENT '人工报废数量',
  `quantity_material_scrap` double(14,2) DEFAULT NULL COMMENT '材料报废数量',
  `quantity_other_scrap` double(14,2) DEFAULT NULL COMMENT '其他报废数量',
  `user_name` varchar(64) DEFAULT NULL COMMENT '报工用户名',
  `nick_name` varchar(64) DEFAULT NULL COMMENT '昵称',
  `feedback_channel` varchar(64) DEFAULT NULL COMMENT '报工途径',
  `feedback_time` datetime DEFAULT NULL COMMENT '报工时间',
  `record_user` varchar(64) DEFAULT NULL COMMENT '记录人',
  `record_nick` varchar(64) DEFAULT NULL COMMENT '记录人名称',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`),
  UNIQUE KEY `uk_badge_scan_status` (`workorder_id`,`workstation_id`,`status`,`attr1`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产报工记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_feedback`
--


--
-- Table structure for table `pro_process`
--

DROP TABLE IF EXISTS `pro_process`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_process` (
  `process_id` bigint NOT NULL AUTO_INCREMENT COMMENT '工序ID',
  `process_code` varchar(64) NOT NULL COMMENT '工序编码',
  `process_name` varchar(255) NOT NULL COMMENT '工序名称',
  `attention` varchar(1000) DEFAULT NULL COMMENT '工艺要求',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`process_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产工序表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_process`
--


--
-- Table structure for table `pro_process_content`
--

DROP TABLE IF EXISTS `pro_process_content`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_process_content` (
  `content_id` bigint NOT NULL AUTO_INCREMENT COMMENT '内容ID',
  `process_id` bigint NOT NULL COMMENT '工序ID',
  `order_num` int DEFAULT '0' COMMENT '顺序编号',
  `content_text` varchar(500) DEFAULT NULL COMMENT '内容说明',
  `device` varchar(255) DEFAULT NULL COMMENT '辅助设备',
  `material` varchar(255) DEFAULT NULL COMMENT '辅助材料',
  `doc_url` varchar(255) DEFAULT NULL COMMENT '材料URL',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`content_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产工序内容表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_process_content`
--


--
-- Table structure for table `pro_route`
--

DROP TABLE IF EXISTS `pro_route`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_route` (
  `route_id` bigint NOT NULL AUTO_INCREMENT COMMENT '工艺路线ID',
  `route_code` varchar(64) NOT NULL COMMENT '工艺路线编号',
  `route_name` varchar(255) NOT NULL COMMENT '工艺路线名称',
  `route_desc` varchar(500) DEFAULT NULL COMMENT '工艺路线说明',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`route_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工艺路线表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_route`
--


--
-- Table structure for table `pro_route_process`
--

DROP TABLE IF EXISTS `pro_route_process`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_route_process` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `route_id` bigint NOT NULL COMMENT '工艺路线ID',
  `process_id` bigint NOT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编码',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `order_num` int DEFAULT '1' COMMENT '序号',
  `next_process_id` bigint NOT NULL COMMENT '工序ID',
  `next_process_code` varchar(64) DEFAULT NULL COMMENT '工序编码',
  `next_process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `link_type` varchar(64) DEFAULT 'SS' COMMENT '与下一道工序关系',
  `default_pre_time` int DEFAULT '0' COMMENT '准备时间',
  `default_suf_time` int DEFAULT '0' COMMENT '等待时间',
  `color_code` char(7) DEFAULT '#00AEF3' COMMENT '甘特图显示颜色',
  `key_flag` varchar(64) DEFAULT 'N' COMMENT '关键工序',
  `is_check` char(1) DEFAULT 'N' COMMENT '是否检验',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工艺组成表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_route_process`
--


--
-- Table structure for table `pro_route_product`
--

DROP TABLE IF EXISTS `pro_route_product`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_route_product` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `route_id` bigint NOT NULL COMMENT '工艺路线ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` int DEFAULT '1' COMMENT '生产数量',
  `production_time` double(12,2) DEFAULT '1.00' COMMENT '生产用时',
  `time_unit_type` varchar(64) DEFAULT 'MINUTE' COMMENT '时间单位',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品制程';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_route_product`
--


--
-- Table structure for table `pro_route_product_bom`
--

DROP TABLE IF EXISTS `pro_route_product_bom`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_route_product_bom` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `route_id` bigint NOT NULL COMMENT '工艺路线ID',
  `process_id` bigint NOT NULL COMMENT '工序ID',
  `product_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `quantity` double(12,2) DEFAULT '1.00' COMMENT '用料比例',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品制程物料BOM表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_route_product_bom`
--


--
-- Table structure for table `pro_shutdown_record`
--

DROP TABLE IF EXISTS `pro_shutdown_record`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_shutdown_record` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(125) DEFAULT NULL COMMENT '工作站名称',
  `machinery_id` bigint DEFAULT NULL COMMENT '设备ID',
  `machinery_code` varchar(64) DEFAULT NULL COMMENT '设备编号',
  `machinery_name` varchar(255) DEFAULT NULL COMMENT '设备名称',
  `shutdown_reason` varchar(500) NOT NULL COMMENT '停机原因',
  `operation_time` datetime DEFAULT NULL COMMENT '操作时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='停机记录记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_shutdown_record`
--


--
-- Table structure for table `pro_sn_process`
--

DROP TABLE IF EXISTS `pro_sn_process`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_sn_process` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水ID',
  `sn_id` bigint NOT NULL COMMENT 'SNID',
  `sn_code` varchar(64) DEFAULT NULL COMMENT 'SN编号',
  `seq_num` int DEFAULT '1' COMMENT '序号',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `input_time` datetime DEFAULT NULL COMMENT '进入工序时间',
  `output_time` datetime DEFAULT NULL COMMENT '出工序时间',
  `quantity_input` double(12,2) DEFAULT NULL COMMENT '投入数量',
  `quantity_output` double(12,2) DEFAULT NULL COMMENT '产出数量',
  `quantity_unquanlify` double(12,2) DEFAULT NULL COMMENT '不合格品数量',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(125) DEFAULT NULL COMMENT '工作站名称',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` varchar(125) DEFAULT NULL COMMENT '名称',
  `ipqc_id` bigint DEFAULT NULL COMMENT '过程检验单ID',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SN流转-工序信息表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_sn_process`
--


--
-- Table structure for table `pro_task`
--

DROP TABLE IF EXISTS `pro_task`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_task` (
  `task_id` bigint NOT NULL AUTO_INCREMENT COMMENT '任务ID',
  `task_code` varchar(64) NOT NULL COMMENT '任务编号',
  `task_name` varchar(255) NOT NULL COMMENT '任务名称',
  `workorder_id` bigint NOT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) NOT NULL COMMENT '生产工单编号',
  `workorder_name` varchar(255) NOT NULL COMMENT '工单名称',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) NOT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) NOT NULL COMMENT '工作站名称',
  `route_id` bigint NOT NULL COMMENT '工艺ID',
  `route_code` varchar(64) DEFAULT NULL COMMENT '工艺编号',
  `process_id` bigint NOT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编码',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `quantity` double(14,2) NOT NULL DEFAULT '1.00' COMMENT '排产数量',
  `quantity_produced` double(14,2) DEFAULT '0.00' COMMENT '已生产数量',
  `quantity_quanlify` double(14,2) DEFAULT '0.00' COMMENT '合格品数量',
  `quantity_unquanlify` double(14,2) DEFAULT '0.00' COMMENT '不良品数量',
  `quantity_changed` double(14,2) DEFAULT '0.00' COMMENT '调整数量',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `start_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '开始生产时间',
  `duration` int DEFAULT '1' COMMENT '生产时长',
  `end_time` datetime DEFAULT NULL COMMENT '完成生产时间',
  `color_code` char(7) DEFAULT '#00AEF3' COMMENT '甘特图显示颜色',
  `request_date` datetime DEFAULT NULL COMMENT '需求日期',
  `status` varchar(64) DEFAULT 'NORMAL',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `finish_date` datetime DEFAULT NULL COMMENT '完成日期',
  `cancel_date` datetime DEFAULT NULL COMMENT '取消日期',
  PRIMARY KEY (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产任务表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_task`
--


--
-- Table structure for table `pro_task_issue`
--

DROP TABLE IF EXISTS `pro_task_issue`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_task_issue` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `task_id` bigint NOT NULL COMMENT '生产任务ID',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `source_doc_id` bigint NOT NULL COMMENT '单据ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '单据编号',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '单据类型',
  `batch_code` varchar(64) DEFAULT NULL COMMENT '投料批次',
  `source_line_id` bigint DEFAULT NULL COMMENT '行ID',
  `item_id` bigint DEFAULT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `quantity_issued` double(12,2) DEFAULT NULL COMMENT '总的投料数量',
  `quantity_available` double(12,2) DEFAULT NULL COMMENT '当前可用数量',
  `quantity_used` double(12,2) DEFAULT NULL COMMENT '当前使用数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产任务投料表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_task_issue`
--


--
-- Table structure for table `pro_trans_consume`
--

DROP TABLE IF EXISTS `pro_trans_consume`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_trans_consume` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `trans_order_id` bigint DEFAULT NULL COMMENT '流转单ID',
  `trans_order_code` varchar(64) DEFAULT NULL COMMENT '流转单编号',
  `task_id` bigint NOT NULL COMMENT '生产任务ID',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `batch_code` varchar(64) DEFAULT NULL COMMENT '批次号',
  `source_doc_id` bigint DEFAULT NULL COMMENT '被消耗单据ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '被消耗单据编号',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '被消耗单据类型',
  `source_line_id` bigint DEFAULT NULL COMMENT '被消耗单据行ID',
  `source_batch_code` varchar(64) DEFAULT NULL COMMENT '被消耗物料批次号',
  `item_id` bigint DEFAULT NULL COMMENT '被消耗产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '被消耗产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '被消耗产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `quantity_consumed` double(12,2) DEFAULT NULL COMMENT '消耗数量',
  `consume_date` datetime DEFAULT NULL COMMENT '消耗时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料消耗记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_trans_consume`
--


--
-- Table structure for table `pro_trans_order`
--

DROP TABLE IF EXISTS `pro_trans_order`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_trans_order` (
  `trans_order_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流转单ID',
  `trans_order_code` varchar(64) DEFAULT NULL COMMENT '流转单编号',
  `task_id` bigint NOT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '生产任务编号',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `batch_code` varchar(64) DEFAULT NULL COMMENT '批次号',
  `item_id` bigint DEFAULT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) NOT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) NOT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `quantity_transfered` double(12,2) DEFAULT NULL COMMENT '流转数量',
  `produce_date` datetime DEFAULT NULL COMMENT '生产日期',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `barcode_url` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`trans_order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='流转单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_trans_order`
--


--
-- Table structure for table `pro_user_workstation`
--

DROP TABLE IF EXISTS `pro_user_workstation`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_user_workstation` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` bigint DEFAULT NULL COMMENT '名称',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(125) DEFAULT NULL COMMENT '工作站名称',
  `operation_time` datetime DEFAULT NULL COMMENT '操作时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户工作站绑定关系';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_user_workstation`
--


--
-- Table structure for table `pro_workorder`
--

DROP TABLE IF EXISTS `pro_workorder`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_workorder` (
  `workorder_id` bigint NOT NULL AUTO_INCREMENT COMMENT '工单ID',
  `workorder_code` varchar(64) NOT NULL COMMENT '工单编码',
  `workorder_name` varchar(255) NOT NULL COMMENT '工单名称',
  `order_source` varchar(64) NOT NULL COMMENT '来源类型',
  `source_code` varchar(64) DEFAULT NULL COMMENT '来源单据',
  `product_id` bigint NOT NULL COMMENT '产品ID',
  `product_code` varchar(64) NOT NULL COMMENT '产品编号',
  `product_name` varchar(255) NOT NULL COMMENT '产品名称',
  `product_spc` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(14,2) NOT NULL DEFAULT '0.00' COMMENT '生产数量',
  `quantity_produced` double(14,2) DEFAULT '0.00' COMMENT '已生产数量',
  `quantity_changed` double(14,2) DEFAULT '0.00' COMMENT '调整数量',
  `quantity_scheduled` double(14,2) DEFAULT '0.00' COMMENT '已排产数量',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `request_date` datetime DEFAULT NULL COMMENT '需求日期',
  `parent_id` bigint NOT NULL DEFAULT '0' COMMENT '父工单',
  `ancestors` varchar(500) NOT NULL COMMENT '所有父节点ID',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `batch_code` varchar(64) DEFAULT NULL,
  `finish_date` datetime DEFAULT NULL COMMENT '完成时间',
  `workorder_type` varchar(64) DEFAULT 'SELF',
  `vendor_id` bigint DEFAULT NULL,
  `vendor_code` varchar(64) DEFAULT NULL,
  `vendor_name` varchar(255) DEFAULT NULL,
  `cancel_date` datetime DEFAULT NULL COMMENT '取消日期',
  serial_no BIGINT NULL,
  serial_origin VARCHAR(16) NULL,
  design_no VARCHAR(128) NULL,
  data_version BIGINT NOT NULL DEFAULT 0,
  production_sheet_version VARCHAR(32) NULL,
  business_order_type VARCHAR(32) NULL,
  order_date DATE NULL,
  purchase_order_no VARCHAR(128) NULL,
  delivery_note VARCHAR(128) NULL,
  packaging_requirements VARCHAR(500) NULL,
  process_requirements VARCHAR(500) NULL,
  polishing_requirements VARCHAR(500) NULL,
  plating_requirements VARCHAR(500) NULL,
  accessory_requirements VARCHAR(500) NULL,
  back_requirements VARCHAR(500) NULL,
  size_description VARCHAR(255) NULL,
  material_description VARCHAR(255) NULL,
  thickness_description VARCHAR(255) NULL,
  production_instructions TEXT NULL,
  quantity_specified TINYINT NULL,
  reorder_source_id BIGINT NULL COMMENT '续订来源订单ID',
  UNIQUE KEY uk_workorder_serial (serial_no),
  KEY idx_workorder_design (design_no),
  KEY idx_workorder_reorder_source (reorder_source_id),
  KEY idx_workorder_client_date (client_code,order_date),
  KEY idx_workorder_due (request_date),
  PRIMARY KEY (`workorder_id`),
  UNIQUE KEY `uk_workorder_code` (`workorder_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产工单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_workorder`
--


--
-- Table structure for table `pro_workorder_bom`
--

DROP TABLE IF EXISTS `pro_workorder_bom`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_workorder_bom` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT 'BOM行ID',
  `workorder_id` bigint NOT NULL COMMENT '生产工单ID',
  `item_id` bigint NOT NULL COMMENT 'BOM物料ID',
  `item_code` varchar(64) NOT NULL COMMENT 'BOM物料编号',
  `item_name` varchar(255) NOT NULL COMMENT 'BOM物料名称',
  `item_spc` varchar(255) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) NOT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `item_or_product` varchar(20) NOT NULL COMMENT '物料产品标识',
  `quantity` double(14,2) NOT NULL DEFAULT '0.00' COMMENT '预计使用量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产工单BOM组成表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_workorder_bom`
--


--
-- Table structure for table `pro_workrecord`
--

DROP TABLE IF EXISTS `pro_workrecord`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `pro_workrecord` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` bigint DEFAULT NULL COMMENT '名称',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(125) DEFAULT NULL COMMENT '工作站名称',
  `operation_flag` char(1) NOT NULL COMMENT '操作类型',
  `operation_time` datetime DEFAULT NULL COMMENT '操作时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上下工记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `pro_workrecord`
--


--
-- Table structure for table `qc_defect`
--

DROP TABLE IF EXISTS `qc_defect`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_defect` (
  `defect_id` bigint NOT NULL AUTO_INCREMENT COMMENT '缺陷ID',
  `defect_code` varchar(64) NOT NULL COMMENT '缺陷编码',
  `defect_name` varchar(500) NOT NULL COMMENT '缺陷描述',
  `index_type` varchar(64) NOT NULL COMMENT '检测项类型',
  `defect_level` varchar(64) NOT NULL COMMENT '缺陷等级',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`defect_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='常见缺陷表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_defect`
--


--
-- Table structure for table `qc_defect_record`
--

DROP TABLE IF EXISTS `qc_defect_record`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_defect_record` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '缺陷ID',
  `qc_type` varchar(64) NOT NULL COMMENT '检验单类型',
  `qc_id` bigint NOT NULL COMMENT '检验单ID',
  `line_id` bigint NOT NULL COMMENT '检验单行ID',
  `defect_name` varchar(500) NOT NULL COMMENT '缺陷描述',
  `defect_level` varchar(64) NOT NULL COMMENT '缺陷等级',
  `defect_quantity` int DEFAULT '1' COMMENT '缺陷数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检验单缺陷记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_defect_record`
--


--
-- Table structure for table `qc_index`
--

DROP TABLE IF EXISTS `qc_index`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_index` (
  `index_id` bigint NOT NULL AUTO_INCREMENT COMMENT '检测项ID',
  `index_code` varchar(64) NOT NULL COMMENT '检测项编码',
  `index_name` varchar(255) NOT NULL COMMENT '检测项名称',
  `index_type` varchar(64) NOT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `qc_result_type` varchar(64) NOT NULL COMMENT '质检值类型',
  `qc_result_spc` varchar(255) DEFAULT NULL COMMENT '值属性',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`index_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检测项表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_index`
--


--
-- Table structure for table `qc_ipqc`
--

DROP TABLE IF EXISTS `qc_ipqc`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_ipqc` (
  `ipqc_id` bigint NOT NULL AUTO_INCREMENT COMMENT '检验单ID',
  `ipqc_code` varchar(64) NOT NULL COMMENT '检验单编号',
  `ipqc_name` varchar(255) DEFAULT NULL COMMENT '检验单名称',
  `ipqc_type` varchar(64) NOT NULL COMMENT '检验类型',
  `template_id` bigint NOT NULL COMMENT '检验模板ID',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `source_line_id` bigint DEFAULT NULL COMMENT '来源单据行ID',
  `workorder_id` bigint NOT NULL COMMENT '工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '工单编码',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '工单名称',
  `task_id` bigint DEFAULT NULL COMMENT '任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '任务编号',
  `task_name` varchar(255) DEFAULT NULL COMMENT '任务名称',
  `workstation_id` bigint NOT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编码',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_check` double(12,4) DEFAULT '1.0000' COMMENT '检测数量',
  `quantity_unqualified` double(12,4) DEFAULT '0.0000' COMMENT '不合格数',
  `quantity_qualified` double(12,4) DEFAULT NULL COMMENT '合格品数量',
  `cr_rate` double(12,2) DEFAULT '0.00' COMMENT '致命缺陷率',
  `maj_rate` double(12,2) DEFAULT '0.00' COMMENT '严重缺陷率',
  `min_rate` double(12,2) DEFAULT '0.00' COMMENT '轻微缺陷率',
  `cr_quantity` double(12,4) DEFAULT '0.0000' COMMENT '致命缺陷数量',
  `maj_quantity` double(12,4) DEFAULT '0.0000' COMMENT '严重缺陷数量',
  `min_quantity` double(12,4) DEFAULT '0.0000' COMMENT '轻微缺陷数量',
  `check_result` varchar(64) DEFAULT NULL COMMENT '检测结果',
  `inspect_date` datetime DEFAULT NULL COMMENT '检测日期',
  `inspector` varchar(64) DEFAULT NULL COMMENT '检测人员',
  `status` varchar(64) DEFAULT NULL COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`ipqc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='过程检验单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_ipqc`
--


--
-- Table structure for table `qc_ipqc_line`
--

DROP TABLE IF EXISTS `qc_ipqc_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_ipqc_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `ipqc_id` bigint NOT NULL COMMENT '检验单ID',
  `index_id` bigint NOT NULL COMMENT '检测项ID',
  `index_code` varchar(64) DEFAULT NULL COMMENT '检测项编码',
  `index_name` varchar(255) DEFAULT NULL COMMENT '检测项名称',
  `index_type` varchar(64) DEFAULT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `check_method` varchar(500) DEFAULT NULL COMMENT '检测要求',
  `stander_val` double(12,4) DEFAULT NULL COMMENT '标准值',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `threshold_max` double(12,4) DEFAULT NULL COMMENT '误差上限',
  `threshold_min` double(12,4) DEFAULT NULL COMMENT '误差下限',
  `cr_quantity` double(12,4) DEFAULT '0.0000' COMMENT '致命缺陷数量',
  `maj_quantity` double(12,4) DEFAULT '0.0000' COMMENT '严重缺陷数量',
  `min_quantity` double(12,4) DEFAULT '0.0000' COMMENT '轻微缺陷数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='过程检验单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_ipqc_line`
--


--
-- Table structure for table `qc_iqc`
--

DROP TABLE IF EXISTS `qc_iqc`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_iqc` (
  `iqc_id` bigint NOT NULL AUTO_INCREMENT COMMENT '来料检验单ID',
  `iqc_code` varchar(64) NOT NULL COMMENT '来料检验单编号',
  `iqc_name` varchar(500) NOT NULL COMMENT '来料检验单名称',
  `template_id` bigint NOT NULL COMMENT '检验模板ID',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `source_line_id` bigint DEFAULT NULL COMMENT '来源单据行ID',
  `vendor_id` bigint NOT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) NOT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) NOT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `vendor_batch` varchar(64) DEFAULT NULL COMMENT '供应商批次号',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_min_check` int DEFAULT '1' COMMENT '最低检测数',
  `quantity_max_unqualified` int DEFAULT '0' COMMENT '最大不合格数',
  `quantity_recived` double(12,2) NOT NULL COMMENT '本次接收数量',
  `quantity_check` int DEFAULT NULL COMMENT '本次检测数量',
  `quantity_qualified` int DEFAULT '0' COMMENT '合格数',
  `quantity_unqualified` int DEFAULT '0' COMMENT '不合格数',
  `cr_rate` double(12,2) DEFAULT '0.00' COMMENT '致命缺陷率',
  `maj_rate` double(12,2) DEFAULT '0.00' COMMENT '严重缺陷率',
  `min_rate` double(12,2) DEFAULT '0.00' COMMENT '轻微缺陷率',
  `cr_quantity` int DEFAULT '0' COMMENT '致命缺陷数量',
  `maj_quantity` int DEFAULT '0' COMMENT '严重缺陷数量',
  `min_quantity` int DEFAULT '0' COMMENT '轻微缺陷数量',
  `check_result` varchar(64) DEFAULT NULL COMMENT '检测结果',
  `recive_date` datetime DEFAULT NULL COMMENT '来料日期',
  `inspect_date` datetime DEFAULT NULL COMMENT '检测日期',
  `inspector` varchar(64) DEFAULT NULL COMMENT '检测人员',
  `status` varchar(64) DEFAULT NULL COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`iqc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='来料检验单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_iqc`
--


--
-- Table structure for table `qc_iqc_defect`
--

DROP TABLE IF EXISTS `qc_iqc_defect`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_iqc_defect` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '缺陷ID',
  `iqc_id` bigint NOT NULL COMMENT '来料检验单ID',
  `line_id` bigint NOT NULL COMMENT '来料检验单行ID',
  `defect_name` varchar(500) NOT NULL COMMENT '缺陷描述',
  `defect_level` varchar(64) NOT NULL COMMENT '缺陷等级',
  `defect_quantity` int DEFAULT '1' COMMENT '缺陷数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='来料检验单缺陷记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_iqc_defect`
--


--
-- Table structure for table `qc_iqc_line`
--

DROP TABLE IF EXISTS `qc_iqc_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_iqc_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `iqc_id` bigint NOT NULL COMMENT '检验单ID',
  `index_id` bigint NOT NULL COMMENT '检测项ID',
  `index_code` varchar(64) DEFAULT NULL COMMENT '检测项编码',
  `index_name` varchar(255) DEFAULT NULL COMMENT '检测项名称',
  `index_type` varchar(64) DEFAULT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `check_method` varchar(500) DEFAULT NULL COMMENT '检测要求',
  `stander_val` double(12,4) DEFAULT NULL COMMENT '标准值',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `threshold_max` double(12,4) DEFAULT NULL COMMENT '误差上限',
  `threshold_min` double(12,4) DEFAULT NULL COMMENT '误差下限',
  `cr_quantity` int DEFAULT '0' COMMENT '致命缺陷数量',
  `maj_quantity` int DEFAULT '0' COMMENT '严重缺陷数量',
  `min_quantity` int DEFAULT '0' COMMENT '轻微缺陷数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='来料检验单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_iqc_line`
--


--
-- Table structure for table `qc_oqc`
--

DROP TABLE IF EXISTS `qc_oqc`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_oqc` (
  `oqc_id` bigint NOT NULL AUTO_INCREMENT COMMENT '出货检验单ID',
  `oqc_code` varchar(64) NOT NULL COMMENT '出货检验单编号',
  `oqc_name` varchar(500) DEFAULT NULL COMMENT '出货检验单名称',
  `template_id` bigint NOT NULL COMMENT '检验模板ID',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `source_line_id` bigint DEFAULT NULL COMMENT '来源单据行ID',
  `client_id` bigint NOT NULL COMMENT '客户ID',
  `client_code` varchar(64) NOT NULL COMMENT '客户编码',
  `client_name` varchar(255) NOT NULL COMMENT '客户名称',
  `batch_code` varchar(64) DEFAULT NULL COMMENT '批次号',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `quantity_min_check` double(12,4) DEFAULT '1.0000' COMMENT '最低检测数',
  `quantity_max_unqualified` double(12,4) DEFAULT '0.0000' COMMENT '最大不合格数',
  `quantity_out` double(12,4) NOT NULL COMMENT '发货数量',
  `quantity_check` double(12,4) NOT NULL COMMENT '本次检测数量',
  `quantity_unqualified` double(12,4) DEFAULT '0.0000' COMMENT '不合格数',
  `quantity_qualified` double(12,4) DEFAULT '0.0000' COMMENT '合格数量',
  `cr_rate` double(12,4) DEFAULT '0.0000' COMMENT '致命缺陷率',
  `maj_rate` double(12,4) DEFAULT '0.0000' COMMENT '严重缺陷率',
  `min_rate` double(12,4) DEFAULT '0.0000' COMMENT '轻微缺陷率',
  `cr_quantity` double(12,4) DEFAULT '0.0000' COMMENT '致命缺陷数量',
  `maj_quantity` double(12,4) DEFAULT '0.0000' COMMENT '严重缺陷数量',
  `min_quantity` double(12,4) DEFAULT '0.0000' COMMENT '轻微缺陷数量',
  `check_result` varchar(64) DEFAULT NULL COMMENT '检测结果',
  `out_date` datetime DEFAULT NULL COMMENT '出货日期',
  `inspect_date` datetime DEFAULT NULL COMMENT '检测日期',
  `inspector` varchar(64) DEFAULT NULL COMMENT '检测人员',
  `status` varchar(64) DEFAULT NULL COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`oqc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='出货检验单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_oqc`
--


--
-- Table structure for table `qc_oqc_line`
--

DROP TABLE IF EXISTS `qc_oqc_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_oqc_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `oqc_id` bigint NOT NULL COMMENT '检验单ID',
  `index_id` bigint NOT NULL COMMENT '检测项ID',
  `index_code` varchar(64) DEFAULT NULL COMMENT '检测项编码',
  `index_name` varchar(255) DEFAULT NULL COMMENT '检测项名称',
  `index_type` varchar(64) DEFAULT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `check_method` varchar(500) DEFAULT NULL COMMENT '检测要求',
  `stander_val` double(12,4) DEFAULT NULL COMMENT '标准值',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `threshold_max` double(12,4) DEFAULT NULL COMMENT '误差上限',
  `threshold_min` double(12,4) DEFAULT NULL COMMENT '误差下限',
  `cr_quantity` double(12,4) DEFAULT '0.0000' COMMENT '致命缺陷数量',
  `maj_quantity` double(12,4) DEFAULT '0.0000' COMMENT '严重缺陷数量',
  `min_quantity` double(12,4) DEFAULT '0.0000' COMMENT '轻微缺陷数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='出货检验单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_oqc_line`
--


--
-- Table structure for table `qc_result`
--

DROP TABLE IF EXISTS `qc_result`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_result` (
  `result_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `result_code` varchar(64) NOT NULL COMMENT '样品编号',
  `source_doc_id` bigint DEFAULT NULL COMMENT '关联的质检单ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '关联的质检单编号',
  `source_doc_name` varchar(255) DEFAULT NULL COMMENT '关联的质检单名称',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '关联的质检单类型',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `sn_code` varchar(255) DEFAULT NULL COMMENT '对应的物资SN',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`result_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检测结果记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_result`
--


--
-- Table structure for table `qc_result_detail`
--

DROP TABLE IF EXISTS `qc_result_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_result_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '流水号',
  `result_id` bigint NOT NULL COMMENT '结果记录ID',
  `index_id` bigint NOT NULL COMMENT '检测项ID',
  `index_type` varchar(64) DEFAULT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `check_method` varchar(500) DEFAULT NULL COMMENT '检测要求',
  `stander_val` double(12,4) DEFAULT NULL COMMENT '标准值',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `threshold_max` double(12,4) DEFAULT NULL COMMENT '误差上限',
  `threshold_min` double(12,4) DEFAULT NULL COMMENT '误差下限',
  `qc_result_type` varchar(64) NOT NULL COMMENT '质检值类型',
  `qc_result_spc` varchar(255) DEFAULT NULL COMMENT '值属性',
  `qc_val_float` float(14,4) DEFAULT NULL COMMENT '浮点值',
  `qc_val_integer` int DEFAULT NULL COMMENT '整数',
  `qc_val_text` varchar(500) DEFAULT NULL COMMENT '文字',
  `qc_val_dict` varchar(64) DEFAULT NULL COMMENT '字典项',
  `qc_val_file` varchar(255) DEFAULT NULL COMMENT '文件',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检测结果明细记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_result_detail`
--


--
-- Table structure for table `qc_rqc`
--

DROP TABLE IF EXISTS `qc_rqc`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_rqc` (
  `rqc_id` bigint NOT NULL AUTO_INCREMENT COMMENT '检验单ID',
  `rqc_code` varchar(64) NOT NULL COMMENT '检验单编号',
  `rqc_name` varchar(500) DEFAULT NULL COMMENT '检验单名称',
  `template_id` bigint NOT NULL COMMENT '检验模板ID',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `source_line_id` bigint DEFAULT NULL COMMENT '来源单据行ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(128) DEFAULT NULL COMMENT '批次号',
  `quantity_check` double(12,4) DEFAULT '1.0000' COMMENT '检测数量',
  `quantity_unqualified` double(12,4) DEFAULT '0.0000' COMMENT '不合格数',
  `quantity_qualified` double(12,4) DEFAULT NULL COMMENT '合格品数量',
  `check_result` varchar(64) DEFAULT NULL COMMENT '检测结果',
  `inspect_date` datetime DEFAULT NULL COMMENT '检测日期',
  `user_id` bigint DEFAULT NULL COMMENT '检测人员ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '检测人员名称',
  `nick_name` varchar(64) DEFAULT NULL COMMENT '检测人员',
  `status` varchar(64) DEFAULT NULL COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`rqc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='退料检验单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_rqc`
--


--
-- Table structure for table `qc_rqc_line`
--

DROP TABLE IF EXISTS `qc_rqc_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_rqc_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `rqc_id` bigint NOT NULL COMMENT '检验单ID',
  `index_id` bigint NOT NULL COMMENT '检测项ID',
  `index_code` varchar(64) DEFAULT NULL COMMENT '检测项编码',
  `index_name` varchar(255) DEFAULT NULL COMMENT '检测项名称',
  `index_type` varchar(64) DEFAULT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `check_method` varchar(500) DEFAULT NULL COMMENT '检测要求',
  `stander_val` double(12,4) DEFAULT NULL COMMENT '标准值',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `threshold_max` double(12,4) DEFAULT NULL COMMENT '误差上限',
  `threshold_min` double(12,4) DEFAULT NULL COMMENT '误差下限',
  `cr_quantity` double(12,4) DEFAULT '0.0000' COMMENT '致命缺陷数量',
  `maj_quantity` double(12,4) DEFAULT '0.0000' COMMENT '严重缺陷数量',
  `min_quantity` double(12,4) DEFAULT '0.0000' COMMENT '轻微缺陷数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='退料检验单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_rqc_line`
--


--
-- Table structure for table `qc_template`
--

DROP TABLE IF EXISTS `qc_template`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_template` (
  `template_id` bigint NOT NULL AUTO_INCREMENT COMMENT '检测模板ID',
  `template_code` varchar(64) NOT NULL COMMENT '检测模板编号',
  `template_name` varchar(255) NOT NULL COMMENT '检测模板名称',
  `qc_types` varchar(255) NOT NULL COMMENT '检测种类',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`template_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检测模板表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_template`
--


--
-- Table structure for table `qc_template_index`
--

DROP TABLE IF EXISTS `qc_template_index`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_template_index` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `template_id` bigint NOT NULL COMMENT '检测模板ID',
  `index_id` bigint NOT NULL COMMENT '检测项ID',
  `index_code` varchar(64) NOT NULL COMMENT '检测项编码',
  `index_name` varchar(255) NOT NULL COMMENT '检测项名称',
  `index_type` varchar(64) NOT NULL COMMENT '检测项类型',
  `qc_tool` varchar(255) DEFAULT NULL COMMENT '检测工具',
  `check_method` varchar(500) DEFAULT NULL COMMENT '检测方法',
  `stander_val` double(12,4) DEFAULT NULL COMMENT '标准值',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `threshold_max` double(12,4) DEFAULT NULL COMMENT '误差上限',
  `threshold_min` double(12,4) DEFAULT NULL COMMENT '误差下限',
  `doc_url` varchar(255) DEFAULT NULL COMMENT '说明图',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检测模板-检测项表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_template_index`
--


--
-- Table structure for table `qc_template_product`
--

DROP TABLE IF EXISTS `qc_template_product`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `qc_template_product` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `template_id` bigint NOT NULL COMMENT '检测模板ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_check` int DEFAULT '1' COMMENT '最低检测数',
  `quantity_unqualified` int DEFAULT '0' COMMENT '最大不合格数',
  `cr_rate` double(12,2) DEFAULT '0.00' COMMENT '最大致命缺陷率',
  `maj_rate` double(12,2) DEFAULT '0.00' COMMENT '最大严重缺陷率',
  `min_rate` double(12,2) DEFAULT '100.00' COMMENT '最大轻微缺陷率',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='检测模板-产品表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `qc_template_product`
--


--
-- Table structure for table `report_chart`
--

DROP TABLE IF EXISTS `report_chart`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `report_chart` (
  `chart_id` bigint NOT NULL AUTO_INCREMENT COMMENT '图表ID',
  `chart_code` varchar(64) NOT NULL COMMENT '图表编号',
  `chart_name` varchar(64) NOT NULL COMMENT '图表名称',
  `chart_type` varchar(64) DEFAULT NULL COMMENT '图表类型',
  `business_type` varchar(64) NOT NULL COMMENT '业务类型',
  `api` varchar(256) DEFAULT NULL COMMENT '接口地址',
  `options` text NOT NULL COMMENT '图表options参数',
  `chart_pic` varchar(128) DEFAULT NULL COMMENT '缩略图地址',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`chart_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='图形报表组件';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `report_chart`
--


--
-- Table structure for table `report_chart_role`
--

DROP TABLE IF EXISTS `report_chart_role`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `report_chart_role` (
  `chart_id` bigint NOT NULL COMMENT '图表ID',
  `role_id` bigint NOT NULL COMMENT '角色ID',
  PRIMARY KEY (`chart_id`,`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='图形报表角色权限';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `report_chart_role`
--


--
-- Table structure for table `sys_attachment`
--

DROP TABLE IF EXISTS `sys_attachment`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_attachment` (
  `attachment_id` bigint NOT NULL AUTO_INCREMENT COMMENT '附件ID',
  `source_doc_id` bigint DEFAULT NULL COMMENT '关联的业务单据ID',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '业务单据类型',
  `file_url` varchar(255) NOT NULL COMMENT '访问URL',
  `base_path` varchar(64) DEFAULT NULL COMMENT '域名',
  `file_name` varchar(255) DEFAULT NULL COMMENT '文件名',
  `orignal_name` varchar(255) DEFAULT NULL COMMENT '原来的文件名',
  `file_type` varchar(64) DEFAULT NULL COMMENT '文件类型',
  `file_size` double(12,2) DEFAULT NULL COMMENT '文件大小',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`attachment_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='附件表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_attachment`
--


--
-- Table structure for table `sys_auto_code_part`
--

DROP TABLE IF EXISTS `sys_auto_code_part`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_auto_code_part` (
  `part_id` bigint NOT NULL AUTO_INCREMENT COMMENT '分段ID',
  `rule_id` bigint NOT NULL COMMENT '规则ID',
  `part_index` int NOT NULL COMMENT '分段序号',
  `part_type` varchar(20) NOT NULL COMMENT '分段类型，INPUTCHAR：输入字符，NOWDATE：当前日期时间，FIXCHAR：固定字符，SERIALNO：流水号',
  `part_code` varchar(64) DEFAULT NULL COMMENT '分段编号',
  `part_name` varchar(255) DEFAULT NULL COMMENT '分段名称',
  `part_length` int NOT NULL COMMENT '分段长度',
  `date_format` varchar(20) DEFAULT NULL,
  `input_character` varchar(64) DEFAULT NULL COMMENT '输入字符',
  `fix_character` varchar(64) DEFAULT NULL COMMENT '固定字符',
  `seria_start_no` int DEFAULT NULL COMMENT '流水号起始值',
  `seria_step` int DEFAULT NULL COMMENT '流水号步长',
  `seria_now_no` int DEFAULT NULL COMMENT '流水号当前值',
  `cycle_flag` char(1) DEFAULT NULL COMMENT '流水号是否循环',
  `cycle_method` varchar(20) DEFAULT NULL COMMENT '循环方式，YEAR：按年，MONTH：按月，DAY：按天，HOUR：按小时，MINITE：按分钟，OTHER：按传入字符变',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`part_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='编码生成规则组成表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_auto_code_part`
--


--
-- Table structure for table `sys_auto_code_result`
--

DROP TABLE IF EXISTS `sys_auto_code_result`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_auto_code_result` (
  `code_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `rule_id` bigint NOT NULL COMMENT '规则ID',
  `gen_date` varchar(20) NOT NULL COMMENT '生成日期时间',
  `gen_index` int DEFAULT NULL COMMENT '最后产生的序号',
  `last_result` varchar(64) DEFAULT NULL COMMENT '最后产生的值',
  `last_serial_no` int DEFAULT NULL COMMENT '最后产生的流水号',
  `last_input_char` varchar(64) DEFAULT NULL COMMENT '最后传入的参数',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`code_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='编码生成记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_auto_code_result`
--


--
-- Table structure for table `sys_auto_code_rule`
--

DROP TABLE IF EXISTS `sys_auto_code_rule`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_auto_code_rule` (
  `rule_id` bigint NOT NULL AUTO_INCREMENT COMMENT '规则ID',
  `rule_code` varchar(64) NOT NULL COMMENT '规则编码',
  `rule_name` varchar(255) NOT NULL COMMENT '规则名称',
  `rule_desc` varchar(500) DEFAULT NULL COMMENT '描述',
  `max_length` int DEFAULT NULL COMMENT '最大长度',
  `is_padded` char(1) NOT NULL COMMENT '是否补齐',
  `padded_char` varchar(20) DEFAULT NULL COMMENT '补齐字符',
  `padded_method` char(1) DEFAULT 'L' COMMENT '补齐方式',
  `enable_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`rule_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='编码生成规则表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_auto_code_rule`
--


--
-- Table structure for table `sys_config`
--

DROP TABLE IF EXISTS `sys_config`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_config` (
  `config_id` int NOT NULL AUTO_INCREMENT COMMENT '参数主键',
  `config_name` varchar(100) DEFAULT '' COMMENT '参数名称',
  `config_key` varchar(100) DEFAULT '' COMMENT '参数键名',
  `config_value` varchar(500) DEFAULT '' COMMENT '参数键值',
  `config_type` char(1) DEFAULT 'N' COMMENT '系统内置（Y是 N否）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`config_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='参数配置表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_config`
--


--
-- Table structure for table `sys_dept`
--

DROP TABLE IF EXISTS `sys_dept`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_dept` (
  `dept_id` bigint NOT NULL AUTO_INCREMENT COMMENT '部门id',
  `parent_id` bigint DEFAULT '0' COMMENT '父部门id',
  `ancestors` varchar(50) DEFAULT '' COMMENT '祖级列表',
  `dept_name` varchar(30) DEFAULT '' COMMENT '部门名称',
  `order_num` int DEFAULT '0' COMMENT '显示顺序',
  `leader` varchar(20) DEFAULT NULL COMMENT '负责人',
  `phone` varchar(11) DEFAULT NULL COMMENT '联系电话',
  `email` varchar(50) DEFAULT NULL COMMENT '邮箱',
  `status` char(1) DEFAULT '0' COMMENT '部门状态（0正常 1停用）',
  `del_flag` char(1) DEFAULT '0' COMMENT '删除标志（0代表存在 2代表删除）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `dept_code` varchar(64) NOT NULL COMMENT '部门编码',
  PRIMARY KEY (`dept_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='部门表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_dept`
--


--
-- Table structure for table `sys_dict_data`
--

DROP TABLE IF EXISTS `sys_dict_data`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_dict_data` (
  `dict_code` bigint NOT NULL AUTO_INCREMENT COMMENT '字典编码',
  `dict_sort` int DEFAULT '0' COMMENT '字典排序',
  `dict_label` varchar(100) DEFAULT '' COMMENT '字典标签',
  `dict_value` varchar(100) DEFAULT '' COMMENT '字典键值',
  `dict_type` varchar(100) DEFAULT '' COMMENT '字典类型',
  `css_class` varchar(100) DEFAULT NULL COMMENT '样式属性（其他样式扩展）',
  `list_class` varchar(100) DEFAULT NULL COMMENT '表格回显样式',
  `is_default` char(1) DEFAULT 'N' COMMENT '是否默认（Y是 N否）',
  `status` char(1) DEFAULT '0' COMMENT '状态（0正常 1停用）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`dict_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='字典数据表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_dict_data`
--


--
-- Table structure for table `sys_dict_type`
--

DROP TABLE IF EXISTS `sys_dict_type`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_dict_type` (
  `dict_id` bigint NOT NULL AUTO_INCREMENT COMMENT '字典主键',
  `dict_name` varchar(100) DEFAULT '' COMMENT '字典名称',
  `dict_type` varchar(100) DEFAULT '' COMMENT '字典类型',
  `status` char(1) DEFAULT '0' COMMENT '状态（0正常 1停用）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`dict_id`),
  UNIQUE KEY `dict_type` (`dict_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='字典类型表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_dict_type`
--


--
-- Table structure for table `sys_job`
--

DROP TABLE IF EXISTS `sys_job`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_job` (
  `job_id` bigint NOT NULL AUTO_INCREMENT COMMENT '任务ID',
  `job_name` varchar(64) NOT NULL DEFAULT '' COMMENT '任务名称',
  `job_group` varchar(64) NOT NULL DEFAULT 'DEFAULT' COMMENT '任务组名',
  `invoke_target` varchar(500) NOT NULL COMMENT '调用目标字符串',
  `cron_expression` varchar(255) DEFAULT '' COMMENT 'cron执行表达式',
  `misfire_policy` varchar(20) DEFAULT '3' COMMENT '计划执行错误策略（1立即执行 2执行一次 3放弃执行）',
  `concurrent` char(1) DEFAULT '1' COMMENT '是否并发执行（0允许 1禁止）',
  `status` char(1) DEFAULT '0' COMMENT '状态（0正常 1暂停）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注信息',
  PRIMARY KEY (`job_id`,`job_name`,`job_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='定时任务调度表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_job`
--


--
-- Table structure for table `sys_job_log`
--

DROP TABLE IF EXISTS `sys_job_log`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_job_log` (
  `job_log_id` bigint NOT NULL AUTO_INCREMENT COMMENT '任务日志ID',
  `job_name` varchar(64) NOT NULL COMMENT '任务名称',
  `job_group` varchar(64) NOT NULL COMMENT '任务组名',
  `invoke_target` varchar(500) NOT NULL COMMENT '调用目标字符串',
  `job_message` varchar(500) DEFAULT NULL COMMENT '日志信息',
  `status` char(1) DEFAULT '0' COMMENT '执行状态（0正常 1失败）',
  `exception_info` varchar(2000) DEFAULT '' COMMENT '异常信息',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (`job_log_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='定时任务调度日志表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_job_log`
--


--
-- Table structure for table `sys_logininfor`
--

DROP TABLE IF EXISTS `sys_logininfor`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_logininfor` (
  `info_id` bigint NOT NULL AUTO_INCREMENT COMMENT '访问ID',
  `user_name` varchar(50) DEFAULT '' COMMENT '用户账号',
  `ipaddr` varchar(128) DEFAULT '' COMMENT '登录IP地址',
  `login_location` varchar(255) DEFAULT '' COMMENT '登录地点',
  `browser` varchar(50) DEFAULT '' COMMENT '浏览器类型',
  `os` varchar(50) DEFAULT '' COMMENT '操作系统',
  `status` char(1) DEFAULT '0' COMMENT '登录状态（0成功 1失败）',
  `msg` varchar(255) DEFAULT '' COMMENT '提示消息',
  `login_time` datetime DEFAULT NULL COMMENT '访问时间',
  PRIMARY KEY (`info_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='系统访问记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_logininfor`
--


--
-- Table structure for table `sys_menu`
--

DROP TABLE IF EXISTS `sys_menu`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_menu` (
  `menu_id` bigint NOT NULL AUTO_INCREMENT COMMENT '菜单ID',
  `menu_name` varchar(50) NOT NULL COMMENT '菜单名称',
  `parent_id` bigint DEFAULT '0' COMMENT '父菜单ID',
  `order_num` int DEFAULT '0' COMMENT '显示顺序',
  `path` varchar(200) DEFAULT '' COMMENT '路由地址',
  `component` varchar(255) DEFAULT NULL COMMENT '组件路径',
  `query` varchar(255) DEFAULT NULL COMMENT '路由参数',
  `is_frame` int DEFAULT '1' COMMENT '是否为外链（0是 1否）',
  `is_cache` int DEFAULT '0' COMMENT '是否缓存（0缓存 1不缓存）',
  `menu_type` char(1) DEFAULT '' COMMENT '菜单类型（M目录 C菜单 F按钮）',
  `visible` char(1) DEFAULT '0' COMMENT '菜单状态（0显示 1隐藏）',
  `status` char(1) DEFAULT '0' COMMENT '菜单状态（0正常 1停用）',
  `perms` varchar(100) DEFAULT NULL COMMENT '权限标识',
  `icon` varchar(100) DEFAULT '#' COMMENT '菜单图标',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  PRIMARY KEY (`menu_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='菜单权限表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_menu`
--


--
-- Table structure for table `sys_message`
--

DROP TABLE IF EXISTS `sys_message`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_message` (
  `message_id` bigint NOT NULL AUTO_INCREMENT COMMENT '附件ID',
  `message_type` varchar(64) NOT NULL COMMENT '消息类型',
  `message_level` varchar(64) NOT NULL COMMENT '消息级别',
  `message_title` varchar(64) DEFAULT NULL COMMENT '标题',
  `message_content` longblob COMMENT '内容',
  `sender_id` bigint DEFAULT NULL COMMENT '发送人ID',
  `sender_name` varchar(64) DEFAULT NULL COMMENT '发送人名称',
  `sender_nick` varchar(64) DEFAULT NULL COMMENT '发送人昵称',
  `recipient_id` bigint NOT NULL COMMENT '接收人ID',
  `recipient_name` varchar(64) DEFAULT NULL COMMENT '接收人名称',
  `recipient_nick` varchar(64) DEFAULT NULL COMMENT '接收人昵称',
  `process_time` datetime DEFAULT NULL COMMENT '处理时间',
  `call_back` varchar(255) DEFAULT NULL COMMENT '回调地址',
  `status` varchar(64) NOT NULL DEFAULT 'UNREAD' COMMENT '状态',
  `deleted_flag` char(1) NOT NULL DEFAULT 'N' COMMENT '是否删除',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='消息表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_message`
--


--
-- Table structure for table `sys_notice`
--

DROP TABLE IF EXISTS `sys_notice`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_notice` (
  `notice_id` int NOT NULL AUTO_INCREMENT COMMENT '公告ID',
  `notice_title` varchar(50) NOT NULL COMMENT '公告标题',
  `notice_type` char(1) NOT NULL COMMENT '公告类型（1通知 2公告）',
  `notice_content` longblob COMMENT '公告内容',
  `status` char(1) DEFAULT '0' COMMENT '公告状态（0正常 1关闭）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(255) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`notice_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='通知公告表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_notice`
--


--
-- Table structure for table `sys_oper_log`
--

DROP TABLE IF EXISTS `sys_oper_log`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_oper_log` (
  `oper_id` bigint NOT NULL AUTO_INCREMENT COMMENT '日志主键',
  `title` varchar(50) DEFAULT '' COMMENT '模块标题',
  `business_type` int DEFAULT '0' COMMENT '业务类型（0其它 1新增 2修改 3删除）',
  `method` varchar(100) DEFAULT '' COMMENT '方法名称',
  `request_method` varchar(10) DEFAULT '' COMMENT '请求方式',
  `operator_type` int DEFAULT '0' COMMENT '操作类别（0其它 1后台用户 2手机端用户）',
  `oper_name` varchar(50) DEFAULT '' COMMENT '操作人员',
  `dept_name` varchar(50) DEFAULT '' COMMENT '部门名称',
  `oper_url` varchar(255) DEFAULT '' COMMENT '请求URL',
  `oper_ip` varchar(128) DEFAULT '' COMMENT '主机地址',
  `oper_location` varchar(255) DEFAULT '' COMMENT '操作地点',
  `oper_param` varchar(2000) DEFAULT '' COMMENT '请求参数',
  `json_result` varchar(2000) DEFAULT '' COMMENT '返回参数',
  `status` int DEFAULT '0' COMMENT '操作状态（0正常 1异常）',
  `error_msg` varchar(2000) DEFAULT '' COMMENT '错误消息',
  `oper_time` datetime DEFAULT NULL COMMENT '操作时间',
  PRIMARY KEY (`oper_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='操作日志记录';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_oper_log`
--


--
-- Table structure for table `sys_post`
--

DROP TABLE IF EXISTS `sys_post`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_post` (
  `post_id` bigint NOT NULL AUTO_INCREMENT COMMENT '岗位ID',
  `post_code` varchar(64) NOT NULL COMMENT '岗位编码',
  `post_name` varchar(50) NOT NULL COMMENT '岗位名称',
  `post_sort` int NOT NULL COMMENT '显示顺序',
  `status` char(1) NOT NULL COMMENT '状态（0正常 1停用）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`post_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='岗位信息表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_post`
--


--
-- Table structure for table `sys_role`
--

DROP TABLE IF EXISTS `sys_role`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_role` (
  `role_id` bigint NOT NULL AUTO_INCREMENT COMMENT '角色ID',
  `role_name` varchar(30) NOT NULL COMMENT '角色名称',
  `role_key` varchar(100) NOT NULL COMMENT '角色权限字符串',
  `role_sort` int NOT NULL COMMENT '显示顺序',
  `data_scope` char(1) DEFAULT '1' COMMENT '数据范围（1：全部数据权限 2：自定数据权限 3：本部门数据权限 4：本部门及以下数据权限）',
  `menu_check_strictly` tinyint(1) DEFAULT '1' COMMENT '菜单树选择项是否关联显示',
  `dept_check_strictly` tinyint(1) DEFAULT '1' COMMENT '部门树选择项是否关联显示',
  `status` char(1) NOT NULL COMMENT '角色状态（0正常 1停用）',
  `del_flag` char(1) DEFAULT '0' COMMENT '删除标志（0代表存在 2代表删除）',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色信息表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_role`
--


--
-- Table structure for table `sys_role_dept`
--

DROP TABLE IF EXISTS `sys_role_dept`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_role_dept` (
  `role_id` bigint NOT NULL COMMENT '角色ID',
  `dept_id` bigint NOT NULL COMMENT '部门ID',
  PRIMARY KEY (`role_id`,`dept_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色和部门关联表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_role_dept`
--


--
-- Table structure for table `sys_role_menu`
--

DROP TABLE IF EXISTS `sys_role_menu`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_role_menu` (
  `role_id` bigint NOT NULL COMMENT '角色ID',
  `menu_id` bigint NOT NULL COMMENT '菜单ID',
  PRIMARY KEY (`role_id`,`menu_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色和菜单关联表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_role_menu`
--


--
-- Table structure for table `sys_todo_list`
--

DROP TABLE IF EXISTS `sys_todo_list`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_todo_list` (
  `task_id` bigint NOT NULL AUTO_INCREMENT COMMENT '代办ID',
  `task_name` varchar(256) NOT NULL COMMENT '代办名称',
  `task_type` int NOT NULL COMMENT '代办类型（0-流程待办，1-业务待办）',
  `sys_code` varchar(64) NOT NULL COMMENT '任务来源系统',
  `url` varchar(256) NOT NULL COMMENT 'Web端回调地址',
  `app_url` varchar(256) NOT NULL COMMENT 'APP端回调地址',
  `h5_url` varchar(256) NOT NULL COMMENT 'H5端回调地址（小程序、公众号等）',
  `priority` varchar(64) DEFAULT 'NORMAL' COMMENT '优先级',
  `business_id` bigint NOT NULL COMMENT '业务ID',
  `business_code` varchar(64) NOT NULL COMMENT '业务编码',
  `business_category` varchar(64) NOT NULL COMMENT '业务大类',
  `business_type` varchar(64) NOT NULL COMMENT '业务分类（小类）',
  `business_name` varchar(256) DEFAULT NULL COMMENT '业务名称',
  `owner_id` bigint NOT NULL COMMENT '代办所属人ID',
  `owner_name` varchar(64) NOT NULL COMMENT '代办所属人用户名',
  `owner_nick` varchar(64) NOT NULL COMMENT '代办所属人名称',
  `creator_id` bigint DEFAULT NULL COMMENT '发起人ID',
  `creator_name` varchar(64) DEFAULT NULL COMMENT '发起人用户名',
  `creator_nick` varchar(64) DEFAULT NULL COMMENT '发起人名称',
  `process_status` varchar(64) DEFAULT NULL COMMENT '流转状态（PASS-正常流转，REJECT-退回上一步，FIRST-退回发起人）',
  `node_name` varchar(128) DEFAULT NULL COMMENT '流程节点名称',
  `status` int DEFAULT '0' COMMENT '状态（0-正常，1-已完成，2-已删除）',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `expire_time` datetime DEFAULT NULL COMMENT '过期时间',
  `complete_time` datetime DEFAULT NULL COMMENT '完成时间',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='通用代办表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_todo_list`
--


--
-- Table structure for table `sys_user`
--

DROP TABLE IF EXISTS `sys_user`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_user` (
  `user_id` bigint NOT NULL AUTO_INCREMENT COMMENT '用户ID',
  `auth_version` bigint NOT NULL DEFAULT 0,
  `dept_id` bigint DEFAULT NULL COMMENT '部门ID',
  `user_name` varchar(30) NOT NULL COMMENT '用户账号',
  `nick_name` varchar(30) NOT NULL COMMENT '用户昵称',
  `user_type` varchar(2) DEFAULT '00' COMMENT '用户类型（00系统用户）',
  `email` varchar(50) DEFAULT '' COMMENT '用户邮箱',
  `phonenumber` varchar(11) DEFAULT '' COMMENT '手机号码',
  `sex` char(1) DEFAULT '0' COMMENT '用户性别（0男 1女 2未知）',
  `avatar` varchar(100) DEFAULT '' COMMENT '头像地址',
  `password` varchar(100) DEFAULT '' COMMENT '密码',
  `status` char(1) DEFAULT '0' COMMENT '帐号状态（0正常 1停用）',
  `del_flag` char(1) DEFAULT '0' COMMENT '删除标志（0代表存在 2代表删除）',
  `login_ip` varchar(128) DEFAULT '' COMMENT '最后登录IP',
  `login_date` datetime DEFAULT NULL COMMENT '最后登录时间',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `remark` varchar(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户信息表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_user`
--


--
-- Table structure for table `sys_user_post`
--

DROP TABLE IF EXISTS `sys_user_post`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_user_post` (
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `post_id` bigint NOT NULL COMMENT '岗位ID',
  PRIMARY KEY (`user_id`,`post_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户与岗位关联表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_user_post`
--


--
-- Table structure for table `sys_user_role`
--

DROP TABLE IF EXISTS `sys_user_role`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_user_role` (
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `role_id` bigint NOT NULL COMMENT '角色ID',
  PRIMARY KEY (`user_id`,`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户和角色关联表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_user_role`
--


--
-- Table structure for table `test_tab`
--

DROP TABLE IF EXISTS `test_tab`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `test_tab` (
  `user_id` int DEFAULT NULL,
  `user_name` varchar(64) DEFAULT NULL,
  `sex` varchar(5) DEFAULT NULL,
  `age` int DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `test_tab`
--


--
-- Table structure for table `tm_tool`
--

DROP TABLE IF EXISTS `tm_tool`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `tm_tool` (
  `tool_id` bigint NOT NULL AUTO_INCREMENT COMMENT '工装夹具ID',
  `tool_code` varchar(64) DEFAULT NULL COMMENT '工装夹具编码',
  `tool_name` varchar(255) NOT NULL COMMENT '工装夹具名称',
  `brand` varchar(255) DEFAULT NULL COMMENT '品牌',
  `spec` varchar(255) DEFAULT NULL COMMENT '型号',
  `tool_type_id` bigint NOT NULL COMMENT '工装夹具类型ID',
  `tool_type_code` varchar(64) DEFAULT NULL COMMENT '工装夹具类型编码',
  `tool_type_name` varchar(255) DEFAULT NULL COMMENT '工装夹具类型名称',
  `code_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否单独编码管理',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '数量',
  `quantity_avail` int DEFAULT '1' COMMENT '可用数量',
  `mainten_type` varchar(20) DEFAULT NULL COMMENT '保养维护类型',
  `next_mainten_period` int DEFAULT NULL COMMENT '下一次保养周期',
  `next_mainten_date` datetime DEFAULT NULL COMMENT '下一次保养日期',
  `status` varchar(64) DEFAULT 'STORE' COMMENT '状态[MES_TOOL_STATUS]',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`tool_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工装夹具清单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `tm_tool`
--


--
-- Table structure for table `tm_tool_type`
--

DROP TABLE IF EXISTS `tm_tool_type`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `tm_tool_type` (
  `tool_type_id` bigint NOT NULL AUTO_INCREMENT COMMENT '工装夹具类型ID',
  `tool_type_code` varchar(64) NOT NULL COMMENT '类型编码',
  `tool_type_name` varchar(255) NOT NULL COMMENT '类型名称',
  `code_flag` char(1) NOT NULL DEFAULT 'Y' COMMENT '是否编码管理',
  `mainten_type` varchar(20) DEFAULT NULL COMMENT '保养维护类型',
  `mainten_period` int DEFAULT NULL COMMENT '保养周期',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`tool_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工装夹具类型表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `tm_tool_type`
--


--
-- Table structure for table `ureport_file_tbl`
--

DROP TABLE IF EXISTS `ureport_file_tbl`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ureport_file_tbl` (
  `id_` int NOT NULL AUTO_INCREMENT,
  `name_` varchar(100) NOT NULL,
  `content_` mediumblob,
  `create_time_` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time_` timestamp NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id_`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `ureport_file_tbl`
--


--
-- Table structure for table `wm_arrival_notice`
--

DROP TABLE IF EXISTS `wm_arrival_notice`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_arrival_notice` (
  `notice_id` bigint NOT NULL AUTO_INCREMENT COMMENT '通知单ID',
  `notice_code` varchar(64) NOT NULL COMMENT '通知单编号',
  `notice_name` varchar(255) NOT NULL COMMENT '通知单名称',
  `po_code` varchar(64) DEFAULT NULL COMMENT '采购订单编号',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `arrival_date` datetime DEFAULT NULL COMMENT '到货日期',
  `contact` varchar(64) DEFAULT NULL COMMENT '联系人',
  `tel` varchar(128) DEFAULT NULL COMMENT '联系方式',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`notice_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='到货通知单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_arrival_notice`
--


--
-- Table structure for table `wm_arrival_notice_line`
--

DROP TABLE IF EXISTS `wm_arrival_notice_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_arrival_notice_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `notice_id` bigint DEFAULT NULL COMMENT '通知单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `quantity_arrival` double(12,2) NOT NULL COMMENT '到货数量',
  `quantity_quanlified` double(12,2) DEFAULT NULL COMMENT '合格数量',
  `iqc_check` char(1) DEFAULT NULL COMMENT '是否来料检验',
  `iqc_id` bigint DEFAULT NULL COMMENT '来料检验单ID',
  `iqc_code` varchar(64) DEFAULT NULL COMMENT '来料检验单编号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='到货通知单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_arrival_notice_line`
--


--
-- Table structure for table `wm_barcode`
--

DROP TABLE IF EXISTS `wm_barcode`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_barcode` (
  `barcode_id` bigint NOT NULL AUTO_INCREMENT COMMENT '条码ID',
  `barcode_formart` varchar(64) NOT NULL COMMENT '条码格式',
  `barcode_type` varchar(64) NOT NULL COMMENT '条码类型',
  `barcode_content` varchar(255) NOT NULL COMMENT '条码内容',
  `bussiness_id` bigint NOT NULL COMMENT '业务ID',
  `bussiness_code` varchar(64) DEFAULT NULL COMMENT '业务编码',
  `bussiness_name` varchar(255) DEFAULT NULL COMMENT '业务名称',
  `barcode_url` varchar(255) DEFAULT NULL COMMENT '条码地址',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '是否生效',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`barcode_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='条码清单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_barcode`
--


--
-- Table structure for table `wm_barcode_config`
--

DROP TABLE IF EXISTS `wm_barcode_config`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_barcode_config` (
  `config_id` bigint NOT NULL AUTO_INCREMENT COMMENT '配置ID',
  `barcode_formart` varchar(64) NOT NULL COMMENT '条码格式',
  `barcode_type` varchar(64) NOT NULL COMMENT '条码类型',
  `content_formart` varchar(255) NOT NULL COMMENT '内容格式',
  `content_example` varchar(255) DEFAULT NULL COMMENT '内容样例',
  `auto_gen_flag` char(1) DEFAULT 'Y' COMMENT '是否自动生成',
  `default_template` varchar(255) DEFAULT NULL COMMENT '默认的打印模板',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '是否生效',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`config_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='条码配置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_barcode_config`
--


--
-- Table structure for table `wm_batch`
--

DROP TABLE IF EXISTS `wm_batch`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_batch` (
  `batch_id` bigint NOT NULL AUTO_INCREMENT COMMENT '批次ID',
  `batch_code` varchar(64) NOT NULL COMMENT '批次编号',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `produce_date` datetime DEFAULT NULL COMMENT '生产日期',
  `expire_date` datetime DEFAULT NULL COMMENT '有效期',
  `recpt_date` datetime DEFAULT NULL COMMENT '入库日期',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `co_code` varchar(64) DEFAULT NULL COMMENT '销售订单编号',
  `po_code` varchar(64) DEFAULT NULL COMMENT '采购订单编号',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `task_id` bigint DEFAULT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '生产任务编号',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编码',
  `tool_id` bigint DEFAULT NULL COMMENT '工具ID',
  `tool_code` varchar(64) DEFAULT NULL COMMENT '工具编号',
  `mold_id` bigint DEFAULT NULL COMMENT '模具ID',
  `mold_code` varchar(64) DEFAULT NULL COMMENT '模具编号',
  `lot_number` varchar(128) DEFAULT NULL COMMENT '生产批号',
  `quality_status` varchar(64) DEFAULT NULL COMMENT '质量状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`batch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='批次记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_batch`
--


--
-- Table structure for table `wm_issue_detail`
--

DROP TABLE IF EXISTS `wm_issue_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_issue_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细行ID',
  `issue_id` bigint DEFAULT NULL COMMENT '领料单ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '领料数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产领料单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_issue_detail`
--


--
-- Table structure for table `wm_issue_header`
--

DROP TABLE IF EXISTS `wm_issue_header`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_issue_header` (
  `issue_id` bigint NOT NULL AUTO_INCREMENT COMMENT '领料单ID',
  `issue_code` varchar(64) NOT NULL COMMENT '领料单编号',
  `issue_name` varchar(255) NOT NULL COMMENT '领料单名称',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `task_id` bigint DEFAULT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '生产任务编码',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `issue_date` datetime DEFAULT NULL COMMENT '领料日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `required_time` datetime DEFAULT NULL COMMENT '需求时间',
  PRIMARY KEY (`issue_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产领料单头表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_issue_header`
--


--
-- Table structure for table `wm_issue_line`
--

DROP TABLE IF EXISTS `wm_issue_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_issue_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `issue_id` bigint DEFAULT NULL COMMENT '领料单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity_issued` double(12,2) NOT NULL COMMENT '领料数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产领料单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_issue_line`
--


--
-- Table structure for table `wm_item_consume`
--

DROP TABLE IF EXISTS `wm_item_consume`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_item_consume` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `task_id` bigint DEFAULT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '生产任务编号',
  `task_name` varchar(255) DEFAULT NULL COMMENT '生产任务名称',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `feedback_id` bigint DEFAULT NULL COMMENT '关联的报工单',
  `consume_date` datetime DEFAULT NULL COMMENT '消耗日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料消耗记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_item_consume`
--


--
-- Table structure for table `wm_item_consume_detail`
--

DROP TABLE IF EXISTS `wm_item_consume_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_item_consume_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint DEFAULT NULL COMMENT '行ID',
  `record_id` bigint DEFAULT NULL COMMENT '消耗记录ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '消耗数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料消耗记录明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_item_consume_detail`
--


--
-- Table structure for table `wm_item_consume_line`
--

DROP TABLE IF EXISTS `wm_item_consume_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_item_consume_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `record_id` bigint DEFAULT NULL COMMENT '消耗记录ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_consume` double(12,2) NOT NULL COMMENT '消耗数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料消耗记录行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_item_consume_line`
--


--
-- Table structure for table `wm_item_recpt`
--

DROP TABLE IF EXISTS `wm_item_recpt`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_item_recpt` (
  `recpt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '入库单ID',
  `recpt_code` varchar(64) NOT NULL COMMENT '入库单编号',
  `recpt_name` varchar(255) NOT NULL COMMENT '入库单名称',
  `iqc_id` bigint DEFAULT NULL COMMENT '来料检验单ID',
  `iqc_code` varchar(64) DEFAULT NULL COMMENT '来料检验单编号',
  `notice_id` bigint DEFAULT NULL COMMENT '到货通知单ID',
  `notice_code` varchar(64) DEFAULT NULL COMMENT '到货通知单编号',
  `po_code` varchar(64) DEFAULT NULL COMMENT '采购订单编号',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `recpt_date` datetime DEFAULT NULL COMMENT '入库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`recpt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料入库单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_item_recpt`
--


--
-- Table structure for table `wm_item_recpt_detail`
--

DROP TABLE IF EXISTS `wm_item_recpt_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_item_recpt_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint DEFAULT NULL COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '入库单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料入库单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_item_recpt_detail`
--


--
-- Table structure for table `wm_item_recpt_line`
--

DROP TABLE IF EXISTS `wm_item_recpt_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_item_recpt_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '入库单ID',
  `notice_line_id` bigint DEFAULT NULL COMMENT '到货通知单行ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity_recived` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `produce_date` datetime DEFAULT NULL COMMENT '生产日期',
  `expire_date` datetime DEFAULT NULL COMMENT '有效期',
  `lot_number` varchar(128) DEFAULT NULL COMMENT '生产批号',
  `iqc_check` char(1) DEFAULT NULL COMMENT '是否来料检验',
  `iqc_id` bigint DEFAULT NULL COMMENT '来料检验单ID',
  `iqc_code` varchar(64) DEFAULT NULL COMMENT '来料检验单编号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物料入库单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_item_recpt_line`
--


--
-- Table structure for table `wm_material_stock`
--

DROP TABLE IF EXISTS `wm_material_stock`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_material_stock` (
  `material_stock_id` bigint NOT NULL AUTO_INCREMENT COMMENT '事务ID',
  `item_type_id` bigint DEFAULT NULL COMMENT '物料类型ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '入库批次号',
  `warehouse_id` bigint NOT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编号',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(64) DEFAULT NULL COMMENT '供应商简称',
  `quantity_onhand` double(12,2) DEFAULT NULL COMMENT '在库数量',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `recpt_date` datetime DEFAULT NULL COMMENT '入库时间',
  `expire_date` datetime DEFAULT NULL COMMENT '库存有效期',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `frozen_flag` char(1) NOT NULL DEFAULT 'N',
  `production_date` datetime DEFAULT NULL,
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  PRIMARY KEY (`material_stock_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_material_stock`
--


--
-- Table structure for table `wm_materialrequest_notice`
--

DROP TABLE IF EXISTS `wm_materialrequest_notice`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_materialrequest_notice` (
  `notice_id` bigint NOT NULL AUTO_INCREMENT COMMENT '通知ID',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstaiton_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `user_id` bigint DEFAULT NULL COMMENT '需求人',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  `nick_name` varchar(128) DEFAULT NULL COMMENT '昵称',
  `request_time` datetime DEFAULT NULL COMMENT '需求时间',
  `start_time` datetime DEFAULT NULL COMMENT '开始备料时间',
  `end_time` datetime DEFAULT NULL COMMENT '完成时间',
  `status` varchar(64) DEFAULT NULL COMMENT '状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`notice_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='备料通知单';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_materialrequest_notice`
--


--
-- Table structure for table `wm_materialrequest_notice_line`
--

DROP TABLE IF EXISTS `wm_materialrequest_notice_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_materialrequest_notice_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `notice_id` bigint NOT NULL COMMENT '通知ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '需求数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='备料通知单明细';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_materialrequest_notice_line`
--


--
-- Table structure for table `wm_misc_issue`
--

DROP TABLE IF EXISTS `wm_misc_issue`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_misc_issue` (
  `issue_id` bigint NOT NULL AUTO_INCREMENT COMMENT '杂项出库单ID',
  `issue_code` varchar(64) NOT NULL COMMENT '杂项出库单编号',
  `issue_name` varchar(255) NOT NULL COMMENT '杂项出库单名称',
  `misc_type` varchar(64) DEFAULT NULL COMMENT '杂项事务类型',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `issue_date` datetime DEFAULT NULL COMMENT '出库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`issue_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='杂项出库单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_misc_issue`
--


--
-- Table structure for table `wm_misc_issue_detail`
--

DROP TABLE IF EXISTS `wm_misc_issue_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_misc_issue_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint DEFAULT NULL COMMENT '行ID',
  `issue_id` bigint DEFAULT NULL COMMENT '杂项出库单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='杂项出库单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_misc_issue_detail`
--


--
-- Table structure for table `wm_misc_issue_line`
--

DROP TABLE IF EXISTS `wm_misc_issue_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_misc_issue_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `issue_id` bigint DEFAULT NULL COMMENT '杂项出库单ID',
  `source_doc_line_id` bigint DEFAULT NULL COMMENT '来源单据行ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity_issued` double(12,2) NOT NULL COMMENT '出库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='杂项出库单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_misc_issue_line`
--


--
-- Table structure for table `wm_misc_recpt`
--

DROP TABLE IF EXISTS `wm_misc_recpt`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_misc_recpt` (
  `recpt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '杂项入库单ID',
  `recpt_code` varchar(64) NOT NULL COMMENT '杂项入库单编号',
  `recpt_name` varchar(255) NOT NULL COMMENT '杂项入库单名称',
  `misc_type` varchar(64) DEFAULT NULL COMMENT '杂项事务类型',
  `source_doc_id` bigint DEFAULT NULL COMMENT '来源单据ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '来源单据编号',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '来源单据类型',
  `recpt_date` datetime DEFAULT NULL COMMENT '入库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`recpt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='杂项入库单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_misc_recpt`
--


--
-- Table structure for table `wm_misc_recpt_detail`
--

DROP TABLE IF EXISTS `wm_misc_recpt_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_misc_recpt_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint DEFAULT NULL COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '杂项入库单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='杂项入库单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_misc_recpt_detail`
--


--
-- Table structure for table `wm_misc_recpt_line`
--

DROP TABLE IF EXISTS `wm_misc_recpt_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_misc_recpt_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '杂项入库单ID',
  `source_doc_line_id` bigint DEFAULT NULL COMMENT '来源单据行ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity_recived` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='杂项入库单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_misc_recpt_line`
--


--
-- Table structure for table `wm_outsource_issue`
--

DROP TABLE IF EXISTS `wm_outsource_issue`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_outsource_issue` (
  `issue_id` bigint NOT NULL AUTO_INCREMENT COMMENT '领料单ID',
  `issue_code` varchar(64) NOT NULL COMMENT '领料单编号',
  `issue_name` varchar(255) NOT NULL COMMENT '领料单名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `issue_date` datetime DEFAULT NULL COMMENT '领料日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`issue_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外协领料单头表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_outsource_issue`
--


--
-- Table structure for table `wm_outsource_issue_detail`
--

DROP TABLE IF EXISTS `wm_outsource_issue_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_outsource_issue_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `issue_id` bigint DEFAULT NULL COMMENT '领料单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '退货数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外协领料单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_outsource_issue_detail`
--


--
-- Table structure for table `wm_outsource_issue_line`
--

DROP TABLE IF EXISTS `wm_outsource_issue_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_outsource_issue_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `issue_id` bigint DEFAULT NULL COMMENT '领料单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_issued` double(12,2) NOT NULL COMMENT '领料数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外协领料单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_outsource_issue_line`
--


--
-- Table structure for table `wm_outsource_recpt`
--

DROP TABLE IF EXISTS `wm_outsource_recpt`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_outsource_recpt` (
  `recpt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '入库单ID',
  `recpt_code` varchar(64) NOT NULL COMMENT '入库单编号',
  `recpt_name` varchar(255) NOT NULL COMMENT '入库单名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '外协工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '外协工单编号',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `recpt_date` datetime DEFAULT NULL COMMENT '入库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`recpt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外协入库单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_outsource_recpt`
--


--
-- Table structure for table `wm_outsource_recpt_detail`
--

DROP TABLE IF EXISTS `wm_outsource_recpt_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_outsource_recpt_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '领料单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外协入库单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_outsource_recpt_detail`
--


--
-- Table structure for table `wm_outsource_recpt_line`
--

DROP TABLE IF EXISTS `wm_outsource_recpt_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_outsource_recpt_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '入库单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_recived` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `produce_date` datetime DEFAULT NULL COMMENT '生产日期',
  `lot_number` varchar(128) DEFAULT NULL COMMENT '生产批号',
  `expire_date` datetime DEFAULT NULL COMMENT '有效期',
  `quality_status` varchar(64) DEFAULT 'NT' COMMENT '质量状态',
  `iqc_check` char(1) DEFAULT NULL COMMENT '是否检验',
  `iqc_id` bigint DEFAULT NULL COMMENT '来料检验单ID',
  `iqc_code` varchar(64) DEFAULT NULL COMMENT '来料检验单编号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='外协入库单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_outsource_recpt_line`
--


--
-- Table structure for table `wm_package`
--

DROP TABLE IF EXISTS `wm_package`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_package` (
  `package_id` bigint NOT NULL AUTO_INCREMENT COMMENT '装箱单ID',
  `parent_id` bigint NOT NULL DEFAULT '0' COMMENT '父箱ID',
  `ancestors` varchar(255) NOT NULL DEFAULT '0' COMMENT '所有父节点ID',
  `package_code` varchar(64) DEFAULT NULL COMMENT '装箱单编号',
  `barcode_id` bigint DEFAULT NULL COMMENT '条码ID',
  `barcode_content` varchar(255) DEFAULT NULL COMMENT '条码内容',
  `barcode_url` varchar(255) DEFAULT NULL COMMENT '条码地址',
  `package_date` datetime NOT NULL COMMENT '装箱日期',
  `so_code` varchar(64) DEFAULT NULL COMMENT '销售订单编号',
  `invoice_code` varchar(255) DEFAULT NULL COMMENT '发票编号',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `package_length` double(12,4) DEFAULT NULL COMMENT '箱长度',
  `package_width` double(12,4) DEFAULT NULL COMMENT '箱宽度',
  `package_height` double(12,4) DEFAULT NULL COMMENT '箱高度',
  `size_unit` varchar(64) DEFAULT NULL COMMENT '尺寸单位',
  `net_weight` double(12,4) DEFAULT NULL COMMENT '净重',
  `cross_weight` double(12,4) DEFAULT NULL COMMENT '毛重',
  `weight_unit` varchar(64) DEFAULT NULL COMMENT '重量单位',
  `inspector` varchar(64) DEFAULT NULL COMMENT '检查员用户名',
  `inspector_name` varchar(64) DEFAULT NULL COMMENT '检查员名称',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '状态',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '是否生效',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`package_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='装箱单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_package`
--


--
-- Table structure for table `wm_package_line`
--

DROP TABLE IF EXISTS `wm_package_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_package_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细行ID',
  `package_id` bigint NOT NULL COMMENT '装箱单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_package` double(12,2) NOT NULL COMMENT '装箱数量',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编号',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `expire_date` datetime DEFAULT NULL COMMENT '有效期',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='装箱明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_package_line`
--


--
-- Table structure for table `wm_pback_header`
--

DROP TABLE IF EXISTS `wm_pback_header`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_pback_header` (
  `pback_id` bigint NOT NULL AUTO_INCREMENT COMMENT '生产退料单ID',
  `pback_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin NOT NULL COMMENT '生产退料单编号',
  `pback_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin NOT NULL COMMENT '生产退料单名称',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '工作站名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '生产工单编码',
  `task_id` bigint DEFAULT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '生产任务编码',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库位名称',
  `pback_date` datetime DEFAULT NULL COMMENT '退料日期',
  `status` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`pback_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb3 COLLATE=utf8mb3_bin COMMENT='生产退料单头表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_pback_header`
--


--
-- Table structure for table `wm_pback_line`
--

DROP TABLE IF EXISTS `wm_pback_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_pback_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `pback_id` bigint DEFAULT NULL COMMENT '生产退料单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '单位',
  `quantity_pback` double(12,2) NOT NULL COMMENT '退料数量',
  `batch_code` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '退料批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb3 COLLATE=utf8mb3_bin COMMENT='生产退料单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_pback_line`
--


--
-- Table structure for table `wm_product_produce`
--

DROP TABLE IF EXISTS `wm_product_produce`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_produce` (
  `record_id` bigint NOT NULL AUTO_INCREMENT COMMENT '入库单ID',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `task_id` bigint DEFAULT NULL COMMENT '生产任务ID',
  `task_code` varchar(64) DEFAULT NULL COMMENT '生产任务编号',
  `task_name` varchar(255) DEFAULT NULL COMMENT '生产任务名称',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `process_id` bigint DEFAULT NULL COMMENT '工序ID',
  `process_code` varchar(64) DEFAULT NULL COMMENT '工序编号',
  `process_name` varchar(255) DEFAULT NULL COMMENT '工序名称',
  `produce_date` datetime DEFAULT NULL COMMENT '生产日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `feedback_id` bigint DEFAULT NULL COMMENT '报工单ID',
  PRIMARY KEY (`record_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品产出记录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_produce`
--


--
-- Table structure for table `wm_product_produce_detail`
--

DROP TABLE IF EXISTS `wm_product_produce_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_produce_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `line_id` bigint DEFAULT NULL COMMENT '明细ID',
  `record_id` bigint DEFAULT NULL COMMENT '产出记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '产出数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品产出记录明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_produce_detail`
--


--
-- Table structure for table `wm_product_produce_line`
--

DROP TABLE IF EXISTS `wm_product_produce_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_produce_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `record_id` bigint DEFAULT NULL COMMENT '产出记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_produce` double(12,2) NOT NULL COMMENT '产出数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `quality_status` varchar(64) DEFAULT NULL COMMENT '质量状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `expire_date` datetime DEFAULT NULL COMMENT '过期日期',
  `lot_number` varchar(128) DEFAULT NULL COMMENT '生产批号',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品产出记录表行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_produce_line`
--


--
-- Table structure for table `wm_product_recpt`
--

DROP TABLE IF EXISTS `wm_product_recpt`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_recpt` (
  `recpt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '入库单ID',
  `recpt_code` varchar(64) NOT NULL COMMENT '入库单编号',
  `recpt_name` varchar(255) DEFAULT NULL COMMENT '入库单名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `item_id` bigint DEFAULT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `recpt_date` datetime DEFAULT NULL COMMENT '入库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`recpt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品入库录表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_recpt`
--


--
-- Table structure for table `wm_product_recpt_detail`
--

DROP TABLE IF EXISTS `wm_product_recpt_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_recpt_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '入库记录ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '入库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品入库记录明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_recpt_detail`
--


--
-- Table structure for table `wm_product_recpt_line`
--

DROP TABLE IF EXISTS `wm_product_recpt_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_recpt_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `recpt_id` bigint DEFAULT NULL COMMENT '入库记录ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_recived` double(12,2) NOT NULL COMMENT '入库数量',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `workorder_name` varchar(255) DEFAULT NULL COMMENT '生产工单名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品入库记录表行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_recpt_line`
--


--
-- Table structure for table `wm_product_sales`
--

DROP TABLE IF EXISTS `wm_product_sales`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_sales` (
  `sales_id` bigint NOT NULL AUTO_INCREMENT COMMENT '出库单ID',
  `sales_code` varchar(64) NOT NULL COMMENT '出库单编号',
  `sales_name` varchar(255) NOT NULL COMMENT '出库单名称',
  `notice_id` bigint DEFAULT NULL COMMENT '通知单ID',
  `notice_code` varchar(64) DEFAULT NULL COMMENT '通知单编号',
  `so_code` varchar(64) DEFAULT NULL COMMENT '销售订单编号',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `recipient` varchar(128) DEFAULT NULL COMMENT '收货人',
  `tel` varchar(128) DEFAULT NULL COMMENT '联系方式',
  `address` varchar(256) DEFAULT NULL COMMENT '收货地址',
  `carrier` varchar(128) DEFAULT NULL COMMENT '承运商',
  `shipping_number` varchar(128) DEFAULT NULL COMMENT '运输单号',
  `sales_date` datetime DEFAULT NULL COMMENT '出库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`sales_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='销售出库单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_sales`
--


--
-- Table structure for table `wm_product_sales_detail`
--

DROP TABLE IF EXISTS `wm_product_sales_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_sales_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `sales_id` bigint DEFAULT NULL COMMENT '销售出库单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '出库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品销售出库记录明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_sales_detail`
--


--
-- Table structure for table `wm_product_sales_line`
--

DROP TABLE IF EXISTS `wm_product_sales_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_sales_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `sales_id` bigint DEFAULT NULL COMMENT '出库记录ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_sales` double(12,2) NOT NULL COMMENT '出库数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `oqc_check` char(1) DEFAULT NULL COMMENT '是否检验',
  `oqc_id` bigint DEFAULT NULL COMMENT '出货检验单ID',
  `oqc_code` varchar(64) DEFAULT NULL COMMENT '出货检验单编号',
  `quality_status` varchar(64) DEFAULT NULL COMMENT '质量状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品销售出库行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_sales_line`
--


--
-- Table structure for table `wm_product_salse`
--

DROP TABLE IF EXISTS `wm_product_salse`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_salse` (
  `salse_id` bigint NOT NULL AUTO_INCREMENT COMMENT '出库单ID',
  `salse_code` varchar(64) NOT NULL COMMENT '出库单编号',
  `salse_name` varchar(255) NOT NULL COMMENT '出库单名称',
  `oqc_id` bigint DEFAULT NULL COMMENT '出货检验单ID',
  `oqc_code` varchar(64) DEFAULT NULL COMMENT '出货检验单编号',
  `so_code` varchar(64) DEFAULT NULL COMMENT '销售订单编号',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `salse_date` datetime DEFAULT NULL COMMENT '出库日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`salse_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='销售出库单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_salse`
--


--
-- Table structure for table `wm_product_salse_line`
--

DROP TABLE IF EXISTS `wm_product_salse_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_product_salse_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `salse_id` bigint DEFAULT NULL COMMENT '出库记录ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_salse` double(12,2) NOT NULL COMMENT '出库数量',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `oqc_check` char(1) DEFAULT 'N',
  `oqc_id` bigint DEFAULT NULL,
  `oqc_code` varchar(64) DEFAULT NULL,
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品销售出库行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_product_salse_line`
--


--
-- Table structure for table `wm_rt_issue`
--

DROP TABLE IF EXISTS `wm_rt_issue`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_issue` (
  `rt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '退料单ID',
  `rt_code` varchar(64) NOT NULL COMMENT '退料单编号',
  `rt_name` varchar(255) DEFAULT NULL COMMENT '退料单名称',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `workorder_code` varchar(64) DEFAULT NULL COMMENT '生产工单编码',
  `workstation_id` bigint DEFAULT NULL COMMENT '工作站ID',
  `workstation_code` varchar(64) DEFAULT NULL COMMENT '工作站编号',
  `workstation_name` varchar(255) DEFAULT NULL COMMENT '工作站名称',
  `rt_type` varchar(64) DEFAULT NULL COMMENT '退料类型',
  `rt_date` datetime DEFAULT NULL COMMENT '退料日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`rt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产退料单头表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_issue`
--


--
-- Table structure for table `wm_rt_issue_detail`
--

DROP TABLE IF EXISTS `wm_rt_issue_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_issue_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细行ID',
  `rt_id` bigint DEFAULT NULL COMMENT '退料单ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '领料数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产退料单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_issue_detail`
--


--
-- Table structure for table `wm_rt_issue_line`
--

DROP TABLE IF EXISTS `wm_rt_issue_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_issue_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `rt_id` bigint DEFAULT NULL COMMENT '退料单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity_rt` double(12,2) NOT NULL COMMENT '退料数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `ipqc_id` bigint DEFAULT NULL COMMENT '对应的质检单ID',
  `ipqc_code` varchar(64) DEFAULT NULL COMMENT '对应的质检单编号',
  `qc_flag` char(1) DEFAULT 'N' COMMENT '是否检验',
  `quality_status` varchar(64) DEFAULT NULL COMMENT '质量状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='生产退料单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_issue_line`
--


--
-- Table structure for table `wm_rt_sales`
--

DROP TABLE IF EXISTS `wm_rt_sales`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_sales` (
  `rt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '退货单ID',
  `rt_code` varchar(64) NOT NULL COMMENT '退货单编号',
  `rt_name` varchar(255) NOT NULL COMMENT '退货单名称',
  `so_code` varchar(64) DEFAULT NULL COMMENT '销售订单编号',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `rt_date` datetime DEFAULT NULL COMMENT '退货日期',
  `rt_reason` varchar(255) DEFAULT NULL COMMENT '退货原因',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`rt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品销售退货单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_sales`
--


--
-- Table structure for table `wm_rt_sales_detail`
--

DROP TABLE IF EXISTS `wm_rt_sales_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_sales_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `rt_id` bigint DEFAULT NULL COMMENT '销售退货单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '退货数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='销售退货记录明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_sales_detail`
--


--
-- Table structure for table `wm_rt_sales_line`
--

DROP TABLE IF EXISTS `wm_rt_sales_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_sales_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `rt_id` bigint DEFAULT NULL COMMENT '退货单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `quantity_rted` double(12,2) NOT NULL COMMENT '退货数量',
  `quality_status` varchar(64) DEFAULT NULL COMMENT '质量状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='产品销售退货行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_sales_line`
--


--
-- Table structure for table `wm_rt_vendor`
--

DROP TABLE IF EXISTS `wm_rt_vendor`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_vendor` (
  `rt_id` bigint NOT NULL AUTO_INCREMENT COMMENT '退货单ID',
  `rt_code` varchar(64) NOT NULL COMMENT '退货单编号',
  `rt_name` varchar(255) NOT NULL COMMENT '退货单名称',
  `po_code` varchar(64) DEFAULT NULL COMMENT '采购订单编号',
  `vendor_id` bigint DEFAULT NULL COMMENT '供应商ID',
  `vendor_code` varchar(64) DEFAULT NULL COMMENT '供应商编码',
  `vendor_name` varchar(255) DEFAULT NULL COMMENT '供应商名称',
  `vendor_nick` varchar(255) DEFAULT NULL COMMENT '供应商简称',
  `rt_reason` varchar(255) DEFAULT NULL COMMENT '退货原因',
  `transport_code` varchar(128) DEFAULT NULL COMMENT '运输单号',
  `transport_tel` varchar(128) DEFAULT NULL COMMENT '联系方式',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `rt_date` datetime DEFAULT NULL COMMENT '退货日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`rt_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='采购退货表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_vendor`
--


--
-- Table structure for table `wm_rt_vendor_detail`
--

DROP TABLE IF EXISTS `wm_rt_vendor_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_vendor_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint DEFAULT NULL COMMENT '行ID',
  `rt_id` bigint DEFAULT NULL COMMENT '退货单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '退货数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='采购退货单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_vendor_detail`
--


--
-- Table structure for table `wm_rt_vendor_line`
--

DROP TABLE IF EXISTS `wm_rt_vendor_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_rt_vendor_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `rt_id` bigint DEFAULT NULL COMMENT '退货单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `quantity_rted` double(12,2) NOT NULL COMMENT '退货数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='供应商退货行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_rt_vendor_line`
--


--
-- Table structure for table `wm_sales_notice`
--

DROP TABLE IF EXISTS `wm_sales_notice`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_sales_notice` (
  `notice_id` bigint NOT NULL AUTO_INCREMENT COMMENT '出库单ID',
  `notice_code` varchar(64) NOT NULL COMMENT '出库单编号',
  `notice_name` varchar(255) NOT NULL COMMENT '出库单名称',
  `so_code` varchar(64) DEFAULT NULL COMMENT '销售订单编号',
  `client_id` bigint DEFAULT NULL COMMENT '客户ID',
  `client_code` varchar(64) DEFAULT NULL COMMENT '客户编码',
  `client_name` varchar(255) DEFAULT NULL COMMENT '客户名称',
  `client_nick` varchar(255) DEFAULT NULL COMMENT '客户简称',
  `sales_date` datetime DEFAULT NULL COMMENT '发货日期',
  `recipient` varchar(64) DEFAULT NULL COMMENT '收货人',
  `tel` varchar(64) DEFAULT NULL COMMENT '联系方式',
  `address` varchar(255) DEFAULT NULL COMMENT '收货地址',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`notice_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='发货通知单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_sales_notice`
--


--
-- Table structure for table `wm_sales_notice_line`
--

DROP TABLE IF EXISTS `wm_sales_notice_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_sales_notice_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `notice_id` bigint DEFAULT NULL COMMENT '通知单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `quantity_sales` double(12,2) NOT NULL COMMENT '发货数量',
  `oqc_check` char(1) DEFAULT NULL COMMENT '是否检验',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='发货通知单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_sales_notice_line`
--


--
-- Table structure for table `wm_sn`
--

DROP TABLE IF EXISTS `wm_sn`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_sn` (
  `sn_id` bigint NOT NULL AUTO_INCREMENT COMMENT 'SN码ID',
  `sn_code` varchar(64) NOT NULL COMMENT 'SN码',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `gen_date` datetime DEFAULT NULL COMMENT '生成时间',
  `workorder_id` bigint DEFAULT NULL COMMENT '生产工单ID',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`sn_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='SN码表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_sn`
--


--
-- Table structure for table `wm_stock_taking`
--

DROP TABLE IF EXISTS `wm_stock_taking`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_stock_taking` (
  `taking_id` bigint NOT NULL AUTO_INCREMENT COMMENT '盘点单ID',
  `taking_code` varchar(64) NOT NULL COMMENT '盘点单编号',
  `taking_name` varchar(255) DEFAULT NULL COMMENT '盘点单名称',
  `taking_date` datetime NOT NULL COMMENT '盘点日期',
  `taking_type` varchar(64) NOT NULL COMMENT '盘点类型',
  `user_id` bigint DEFAULT NULL COMMENT '盘点人ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '盘点人用户名',
  `nick_name` varchar(64) DEFAULT NULL COMMENT '盘点人',
  `blind_flag` char(1) DEFAULT 'N' COMMENT '是否盲盘',
  `frozen_flag` char(1) DEFAULT 'Y' COMMENT '是否库存冻结',
  `plan_id` bigint DEFAULT NULL COMMENT '方案ID',
  `plan_code` varchar(64) DEFAULT NULL COMMENT '方案编号',
  `plan_name` varchar(128) DEFAULT NULL COMMENT '方案名称',
  `start_time` datetime DEFAULT NULL COMMENT '开始时间',
  `end_time` datetime DEFAULT NULL COMMENT '结束时间',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`taking_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存盘点任务表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_stock_taking`
--


--
-- Table structure for table `wm_stock_taking_line`
--

DROP TABLE IF EXISTS `wm_stock_taking_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_stock_taking_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `taking_id` bigint DEFAULT NULL COMMENT '报废单ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(128) DEFAULT NULL COMMENT '批次编号',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '数量',
  `taking_quantity` int DEFAULT NULL COMMENT '盘点数量',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `taking_status` varchar(64) NOT NULL DEFAULT 'LOSS' COMMENT '盘点状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存盘点明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_stock_taking_line`
--


--
-- Table structure for table `wm_stock_taking_param`
--

DROP TABLE IF EXISTS `wm_stock_taking_param`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_stock_taking_param` (
  `param_id` bigint NOT NULL AUTO_INCREMENT COMMENT '盘点单ID',
  `plan_id` bigint NOT NULL COMMENT '盘点单编号',
  `param_type` varchar(64) DEFAULT NULL COMMENT '条件类型',
  `param_value_id` bigint DEFAULT NULL COMMENT '条件值ID',
  `param_value_code` varchar(64) DEFAULT NULL COMMENT '条件值编码',
  `param_value_name` varchar(128) DEFAULT NULL COMMENT '条件值名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`param_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存盘点方案参数表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_stock_taking_param`
--


--
-- Table structure for table `wm_stock_taking_plan`
--

DROP TABLE IF EXISTS `wm_stock_taking_plan`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_stock_taking_plan` (
  `plan_id` bigint NOT NULL AUTO_INCREMENT COMMENT '盘点单ID',
  `plan_code` varchar(64) NOT NULL COMMENT '盘点单编号',
  `plan_name` varchar(255) DEFAULT NULL COMMENT '盘点单名称',
  `taking_type` varchar(64) NOT NULL COMMENT '盘点类型',
  `start_time` datetime DEFAULT NULL COMMENT '开始时间',
  `end_time` datetime DEFAULT NULL COMMENT '结束时间',
  `blind_flag` char(1) DEFAULT 'N' COMMENT '是否盲盘',
  `frozen_flag` char(1) DEFAULT 'Y' COMMENT '是否库存冻结',
  `enable_flag` char(1) DEFAULT 'Y' COMMENT '是否启用',
  `data_sql` text COMMENT '数据过滤SQL',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`plan_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存盘点方案表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_stock_taking_plan`
--


--
-- Table structure for table `wm_stock_taking_result`
--

DROP TABLE IF EXISTS `wm_stock_taking_result`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_stock_taking_result` (
  `result_id` bigint NOT NULL AUTO_INCREMENT COMMENT '结果ID',
  `taking_id` bigint DEFAULT NULL COMMENT '盘点单ID',
  `line_id` bigint DEFAULT NULL COMMENT '行ID',
  `material_stock_id` bigint DEFAULT NULL COMMENT '库存ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(128) DEFAULT NULL COMMENT '批次编号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '数量',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`result_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存盘点结果表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_stock_taking_result`
--


--
-- Table structure for table `wm_storage_area`
--

DROP TABLE IF EXISTS `wm_storage_area`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_storage_area` (
  `area_id` bigint NOT NULL AUTO_INCREMENT COMMENT '库位ID',
  `area_code` varchar(64) NOT NULL COMMENT '库位编码',
  `area_name` varchar(255) NOT NULL COMMENT '库位名称',
  `location_id` bigint NOT NULL COMMENT '库区ID',
  `area` double(8,2) DEFAULT NULL COMMENT '面积',
  `max_loa` double(8,2) DEFAULT NULL COMMENT '最大载重量',
  `position_x` int DEFAULT NULL COMMENT '库位位置X',
  `position_y` int DEFAULT NULL COMMENT '库位位置y',
  `position_z` int DEFAULT NULL COMMENT '库位位置z',
  `enable_flag` char(1) DEFAULT NULL COMMENT '是否启用',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `frozen_flag` char(1) NOT NULL DEFAULT 'N',
  `product_mixing` char(1) DEFAULT 'Y' COMMENT '是否允许产品混放',
  `batch_mixing` char(1) DEFAULT 'Y' COMMENT '是否允许批次混放',
  PRIMARY KEY (`area_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库位表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_storage_area`
--


--
-- Table structure for table `wm_storage_location`
--

DROP TABLE IF EXISTS `wm_storage_location`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_storage_location` (
  `location_id` bigint NOT NULL AUTO_INCREMENT COMMENT '库区ID',
  `location_code` varchar(64) NOT NULL COMMENT '库区编码',
  `location_name` varchar(255) NOT NULL COMMENT '库区名称',
  `warehouse_id` bigint NOT NULL COMMENT '仓库ID',
  `area` double(12,2) DEFAULT NULL COMMENT '面积',
  `area_flag` char(1) DEFAULT 'N' COMMENT '是否开启库位管理',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `frozen_flag` char(1) NOT NULL DEFAULT 'N',
  PRIMARY KEY (`location_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库区表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_storage_location`
--


--
-- Table structure for table `wm_transaction`
--

DROP TABLE IF EXISTS `wm_transaction`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_transaction` (
  `transaction_id` bigint NOT NULL AUTO_INCREMENT COMMENT '事务ID',
  `transaction_type` varchar(64) NOT NULL COMMENT '事务类型',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(128) DEFAULT NULL COMMENT '单位名称',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint NOT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `pakcage_id` bigint DEFAULT NULL COMMENT '容器ID',
  `package_code` varchar(64) DEFAULT NULL COMMENT '容器编号',
  `source_doc_type` varchar(64) DEFAULT NULL COMMENT '单据类型',
  `source_doc_id` bigint DEFAULT NULL COMMENT '单据ID',
  `source_doc_code` varchar(64) DEFAULT NULL COMMENT '单据编号',
  `source_doc_line_id` bigint DEFAULT NULL COMMENT '单据行ID',
  `material_stock_id` bigint NOT NULL COMMENT '库存记录ID',
  `transaction_flag` int DEFAULT '1' COMMENT '库存方向',
  `transaction_quantity` double(12,2) DEFAULT NULL COMMENT '事务数量',
  `transaction_date` datetime DEFAULT NULL COMMENT '事务日期',
  `related_transaction_id` bigint DEFAULT NULL COMMENT '关联的事务ID',
  `erp_date` datetime DEFAULT NULL COMMENT 'ERP账期',
  `recpt_date` datetime DEFAULT NULL COMMENT '接收日期',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`transaction_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='库存事务表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_transaction`
--


--
-- Table structure for table `wm_transfer`
--

DROP TABLE IF EXISTS `wm_transfer`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_transfer` (
  `transfer_id` bigint NOT NULL AUTO_INCREMENT COMMENT '转移单ID',
  `transfer_code` varchar(64) NOT NULL COMMENT '转移单编号',
  `transfer_name` varchar(255) DEFAULT NULL COMMENT '转移单名称',
  `transfer_type` varchar(64) NOT NULL COMMENT '转移单类型',
  `delivery_flag` char(1) DEFAULT 'N' COMMENT '是否配送',
  `recipient` varchar(64) DEFAULT NULL COMMENT '收货人',
  `tel` varchar(128) DEFAULT NULL COMMENT '联系方式',
  `destination` varchar(255) DEFAULT NULL COMMENT '目的地',
  `carrier` varchar(64) DEFAULT NULL COMMENT '承运商',
  `shipping_number` varchar(128) DEFAULT NULL COMMENT '运输单号',
  `transfer_date` datetime DEFAULT NULL COMMENT '转移日期',
  `status` varchar(64) DEFAULT 'PREPARE' COMMENT '单据状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `confirm_flag` char(1) DEFAULT 'N' COMMENT '是否已确认',
  PRIMARY KEY (`transfer_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='转移单表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_transfer`
--


--
-- Table structure for table `wm_transfer_detail`
--

DROP TABLE IF EXISTS `wm_transfer_detail`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_transfer_detail` (
  `detail_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细ID',
  `line_id` bigint NOT NULL COMMENT '行ID',
  `transfer_id` bigint DEFAULT NULL COMMENT '转移单ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity` double(12,2) NOT NULL COMMENT '转移数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='转移调拨单明细表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_transfer_detail`
--


--
-- Table structure for table `wm_transfer_line`
--

DROP TABLE IF EXISTS `wm_transfer_line`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_transfer_line` (
  `line_id` bigint NOT NULL AUTO_INCREMENT COMMENT '明细行ID',
  `transfer_id` bigint NOT NULL COMMENT '装箱单ID',
  `material_stock_id` bigint NOT NULL COMMENT '库存记录ID',
  `item_id` bigint NOT NULL COMMENT '产品物料ID',
  `item_code` varchar(64) DEFAULT NULL COMMENT '产品物料编码',
  `item_name` varchar(255) DEFAULT NULL COMMENT '产品物料名称',
  `specification` varchar(500) DEFAULT NULL COMMENT '规格型号',
  `unit_of_measure` varchar(64) DEFAULT NULL COMMENT '单位',
  `unit_name` varchar(64) DEFAULT NULL COMMENT '单位名称',
  `quantity_transfer` double(12,2) NOT NULL COMMENT '转移数量',
  `batch_id` bigint DEFAULT NULL COMMENT '批次ID',
  `batch_code` varchar(255) DEFAULT NULL COMMENT '批次号',
  `warehouse_id` bigint DEFAULT NULL COMMENT '仓库ID',
  `warehouse_code` varchar(64) DEFAULT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) DEFAULT NULL COMMENT '仓库名称',
  `location_id` bigint DEFAULT NULL COMMENT '库区ID',
  `location_code` varchar(64) DEFAULT NULL COMMENT '库区编码',
  `location_name` varchar(255) DEFAULT NULL COMMENT '库区名称',
  `area_id` bigint DEFAULT NULL COMMENT '库位ID',
  `area_code` varchar(64) DEFAULT NULL COMMENT '库位编码',
  `area_name` varchar(255) DEFAULT NULL COMMENT '库位名称',
  `quality_status` varchar(64) DEFAULT NULL COMMENT '质量状态',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  PRIMARY KEY (`line_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='转移单行表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_transfer_line`
--


--
-- Table structure for table `wm_warehouse`
--

DROP TABLE IF EXISTS `wm_warehouse`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wm_warehouse` (
  `warehouse_id` bigint NOT NULL AUTO_INCREMENT COMMENT '仓库ID',
  `warehouse_code` varchar(64) NOT NULL COMMENT '仓库编码',
  `warehouse_name` varchar(255) NOT NULL COMMENT '仓库名称',
  `location` varchar(500) DEFAULT NULL COMMENT '位置',
  `area` double(12,2) DEFAULT NULL COMMENT '面积',
  `charge` varchar(64) DEFAULT NULL COMMENT '负责人',
  `remark` varchar(500) DEFAULT '' COMMENT '备注',
  `attr1` varchar(64) DEFAULT NULL COMMENT '预留字段1',
  `attr2` varchar(255) DEFAULT NULL COMMENT '预留字段2',
  `attr3` int DEFAULT '0' COMMENT '预留字段3',
  `attr4` int DEFAULT '0' COMMENT '预留字段4',
  `create_by` varchar(64) DEFAULT '' COMMENT '创建者',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `update_by` varchar(64) DEFAULT '' COMMENT '更新者',
  `update_time` datetime DEFAULT NULL COMMENT '更新时间',
  `frozen_flag` char(1) NOT NULL DEFAULT 'N',
  `user_id` bigint DEFAULT NULL COMMENT '用户ID',
  `user_name` varchar(64) DEFAULT NULL COMMENT '用户名',
  PRIMARY KEY (`warehouse_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='仓库表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `wm_warehouse`
--


--
-- Dumping events for database 'forgeflow_mes'
--

--
-- Dumping routines for database 'forgeflow_mes'
--
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;


-- Coloring work: one receipt batch per upstream handoff; detail actions are immutable events.
CREATE TABLE IF NOT EXISTS mes_coloring_batch (
 batch_id BIGINT NOT NULL AUTO_INCREMENT,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 source_type VARCHAR(32) NOT NULL,
 source_record_id VARCHAR(96) NOT NULL,
 order_no VARCHAR(64) NOT NULL,
 design_no VARCHAR(128) NULL,
 style_name VARCHAR(255) NULL,
 batch_no VARCHAR(96) NOT NULL,
 production_type VARCHAR(16) NOT NULL,
 source_name VARCHAR(128) NOT NULL,
 source_order_no VARCHAR(96) NULL,
 handoff_qty INT NOT NULL,
 handoff_date DATE NOT NULL,
 due_date DATE NULL,
 destination_name VARCHAR(128) NULL,
 process_note TEXT NULL,
 color_name VARCHAR(128) NULL,
 color_code VARCHAR(128) NULL,
 color_position VARCHAR(255) NULL,
 reference_json MEDIUMTEXT NULL,
 remark VARCHAR(1000) NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'WAIT_RECEIVE',
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 PRIMARY KEY (batch_id),
 UNIQUE KEY uk_coloring_source (source_type,source_record_id),
 KEY idx_coloring_order_batch (workorder_id,batch_no),
 KEY idx_coloring_stage (stage_id),
 KEY idx_coloring_status_date (status,handoff_date),
 CONSTRAINT fk_coloring_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT ck_coloring_handoff_qty CHECK (handoff_qty > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_action (
 action_id BIGINT NOT NULL AUTO_INCREMENT,
 batch_id BIGINT NOT NULL,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 action_type VARCHAR(24) NOT NULL,
 related_action_id BIGINT NULL,
 quantity INT NOT NULL DEFAULT 0,
 received_qty INT NULL,
 available_qty INT NULL,
 passed_qty INT NULL,
 rejected_qty INT NULL,
 rework_qty INT NULL,
 exception_qty INT NULL,
 reason VARCHAR(1000) NULL,
 actor_user_id BIGINT NOT NULL,
 actor_name VARCHAR(128) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (action_id),
 UNIQUE KEY uk_coloring_operation (operation_id),
 KEY idx_coloring_action_batch_type (batch_id,action_type,action_id),
 KEY idx_coloring_action_relation (related_action_id),
 CONSTRAINT fk_coloring_action_batch FOREIGN KEY (batch_id) REFERENCES mes_coloring_batch(batch_id),
 CONSTRAINT fk_coloring_action_related FOREIGN KEY (related_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT ck_coloring_action_qty CHECK (quantity >= 0 AND (received_qty IS NULL OR received_qty >= 0)
   AND (available_qty IS NULL OR available_qty >= 0) AND (passed_qty IS NULL OR passed_qty >= 0)
   AND (rejected_qty IS NULL OR rejected_qty >= 0) AND (rework_qty IS NULL OR rework_qty >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_defect (
 defect_id BIGINT NOT NULL AUTO_INCREMENT,
 inspection_action_id BIGINT NOT NULL,
 line_no INT NOT NULL,
 reason VARCHAR(1000) NOT NULL,
 rejected_qty INT NOT NULL,
 rework_qty INT NOT NULL,
 remark VARCHAR(1000) NULL,
 PRIMARY KEY (defect_id),
 UNIQUE KEY uk_coloring_defect_line (inspection_action_id,line_no),
 CONSTRAINT fk_coloring_defect_inspection FOREIGN KEY (inspection_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT ck_coloring_defect_qty CHECK (rejected_qty>0 AND rework_qty BETWEEN 0 AND rejected_qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_rework_source (
 reinspection_action_id BIGINT NOT NULL,
 source_defect_id BIGINT NOT NULL,
 PRIMARY KEY (reinspection_action_id),
 KEY idx_coloring_rework_defect (source_defect_id),
 CONSTRAINT fk_coloring_rework_action FOREIGN KEY (reinspection_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT fk_coloring_rework_defect FOREIGN KEY (source_defect_id) REFERENCES mes_coloring_defect(defect_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_photo (
 photo_id BIGINT NOT NULL AUTO_INCREMENT,
 report_action_id BIGINT NULL,
 inspection_action_id BIGINT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 size_bytes BIGINT NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 removed_at DATETIME NULL,
 removed_by BIGINT NULL,
 PRIMARY KEY (photo_id),
 UNIQUE KEY uk_coloring_photo_storage (storage_key),
 KEY idx_coloring_photo_report (report_action_id,removed_at),
 KEY idx_coloring_photo_inspection (inspection_action_id,removed_at),
 CONSTRAINT fk_coloring_photo_report FOREIGN KEY (report_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT fk_coloring_photo_inspection FOREIGN KEY (inspection_action_id) REFERENCES mes_coloring_action(action_id),
 CONSTRAINT ck_coloring_photo_owner CHECK ((report_action_id IS NOT NULL) <> (inspection_action_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Additive Phase 1 tables. Never import a clean-install dump into an existing database.
CREATE TABLE IF NOT EXISTS badge_order_flow (
 flow_id BIGINT NOT NULL AUTO_INCREMENT,
 workorder_id BIGINT NOT NULL,
 flow_status VARCHAR(32) NOT NULL,
 current_stage_id BIGINT NULL,
 qr_payload VARCHAR(512) NOT NULL,
 create_operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_by BIGINT NOT NULL,
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME NOT NULL,
 started_at DATETIME NULL,
 closed_at DATETIME NULL,
 updated_at DATETIME NOT NULL,
 template_version VARCHAR(32) NULL,
 create_request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 PRIMARY KEY (flow_id),
 UNIQUE KEY uk_flow_workorder (workorder_id),
 UNIQUE KEY uk_flow_create_operation (create_operation_id),
 KEY idx_flow_status_updated (flow_status, updated_at),
 CONSTRAINT fk_flow_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS badge_order_stage (
 stage_id BIGINT NOT NULL AUTO_INCREMENT,
 flow_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 seq_no INT NOT NULL,
 workshop_id BIGINT NOT NULL,
 workshop_code_snapshot VARCHAR(64) NOT NULL,
 workshop_name_snapshot VARCHAR(255) NOT NULL,
 workstation_id BIGINT NULL,
 stage_status VARCHAR(32) NOT NULL,
 attempt_no INT NOT NULL DEFAULT 1,
 handed_off_at DATETIME NULL,
 received_at DATETIME NULL,
 completed_at DATETIME NULL,
 received_by BIGINT NULL,
 completed_by BIGINT NULL,
 updated_at DATETIME NOT NULL,
 PRIMARY KEY (stage_id),
 UNIQUE KEY uk_stage_sequence (flow_id, seq_no),
 KEY idx_stage_department_status (workshop_id, stage_status),
 KEY idx_stage_workorder (workorder_id),
 CONSTRAINT fk_stage_flow FOREIGN KEY (flow_id) REFERENCES badge_order_flow(flow_id),
 CONSTRAINT fk_stage_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS badge_order_flow_event (
 event_id BIGINT NOT NULL AUTO_INCREMENT,
 flow_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NULL,
 event_type VARCHAR(40) NOT NULL,
 attempt_no INT NULL,
 from_status VARCHAR(32) NULL,
 to_status VARCHAR(32) NULL,
 actor_user_id BIGINT NULL,
 actor_workshop_id BIGINT NULL,
 remark VARCHAR(1000) NULL,
 operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source VARCHAR(24) NOT NULL,
 created_at DATETIME NOT NULL,
 PRIMARY KEY (event_id),
 UNIQUE KEY uk_flow_event_operation (workorder_id, operation_id),
 KEY idx_event_order (workorder_id, event_id),
 KEY idx_event_stage_time (stage_id, created_at),
 CONSTRAINT fk_event_flow FOREIGN KEY (flow_id) REFERENCES badge_order_flow(flow_id),
 CONSTRAINT fk_event_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
 CONSTRAINT fk_event_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Phase 2 transactional action receipts
CREATE TABLE IF NOT EXISTS badge_order_flow_operation (
  workorder_id BIGINT NOT NULL,
  operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  actor_user_id BIGINT NOT NULL,
  action_name VARCHAR(32) NOT NULL,
  scope_stage_id BIGINT NULL,
  request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  result_version BIGINT NOT NULL,
  result_flow_status VARCHAR(32) NOT NULL,
  result_current_stage_id BIGINT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (workorder_id, operation_id),
  CONSTRAINT fk_flow_operation_order FOREIGN KEY (workorder_id) REFERENCES badge_order_flow(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Order management v1 clean installation.
CREATE TABLE IF NOT EXISTS pro_workorder_serial_sequence (
 sequence_key VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 current_value BIGINT NOT NULL,
 CONSTRAINT ck_order_sequence CHECK (current_value>=100000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- A counter, not 100000 empty orders. Never reset an existing counter.
INSERT IGNORE INTO pro_workorder_serial_sequence(sequence_key,current_value) VALUES ('ORDER',100000);

CREATE TABLE IF NOT EXISTS pro_workorder_finance (
 workorder_id BIGINT NOT NULL PRIMARY KEY,
 unit_price DECIMAL(18,4) NULL,
 mold_fee DECIMAL(18,2) NULL,
 sample_amount DECIMAL(18,2) NULL COMMENT 'Excel 打样: independent entered value; no inferred calculation',
 freight DECIMAL(18,2) NULL,
 amount DECIMAL(18,2) NULL,
 amount_with_sample_freight DECIMAL(18,2) NULL,
 paid_amount DECIMAL(18,2) NULL,
 payment_reference VARCHAR(512) NULL,
 currency_code CHAR(3) NULL,
 finance_note VARCHAR(2000) NULL,
 finance_version BIGINT NOT NULL DEFAULT 0,
 updated_by BIGINT NULL,
 updated_at DATETIME NULL,
 CONSTRAINT fk_order_finance_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS pro_workorder_change_operation (
 workorder_id BIGINT NOT NULL,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 actor_user_id BIGINT NOT NULL,
 action_name VARCHAR(32) NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 result_version BIGINT NOT NULL,
 before_json JSON NULL,
 after_json JSON NULL,
 reason VARCHAR(1000) NULL,
 created_at DATETIME NOT NULL,
 PRIMARY KEY (workorder_id,operation_id),
 CONSTRAINT fk_order_change_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS pro_workorder_artwork (
 artwork_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 upload_operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 uploaded_by BIGINT NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 mime_type VARCHAR(32) NOT NULL,
 size_bytes BIGINT NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 width_px INT NOT NULL,
 height_px INT NOT NULL,
 sort_order INT NOT NULL DEFAULT 0,
 caption VARCHAR(500) NULL,
 status VARCHAR(16) NOT NULL,
 created_at DATETIME NOT NULL,
 deleted_at DATETIME NULL,
 deleted_by BIGINT NULL,
 UNIQUE KEY uk_order_artwork_upload (workorder_id,upload_operation_id),
 UNIQUE KEY uk_order_artwork_storage (storage_key),
 KEY idx_order_artwork_ready (workorder_id,status,sort_order,artwork_id),
 CONSTRAINT fk_order_artwork_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Additive metadata for imported source records. Production application requires separate approval.
CREATE TABLE IF NOT EXISTS history_order_source (
 workorder_id BIGINT NOT NULL,
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_sheet VARCHAR(128) NOT NULL,
 source_row INT NOT NULL,
 raw_source JSON NOT NULL,
 original_progress_date TEXT NULL,
 original_progress_detail TEXT NULL,
 progress_version BIGINT NOT NULL DEFAULT 0,
 artwork_missing TINYINT NOT NULL DEFAULT 0,
 PRIMARY KEY(workorder_id),
 UNIQUE KEY uk_history_source_row(source_sha256,source_sheet,source_row),
 CONSTRAINT fk_history_source_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Additive history import journal. No business rows are modified by this migration.
CREATE TABLE IF NOT EXISTS history_import_authority (
 db_principal VARCHAR(288) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL PRIMARY KEY,
 actor_user_id BIGINT NOT NULL, enabled TINYINT NOT NULL DEFAULT 0,
 CONSTRAINT fk_history_authority_user FOREIGN KEY(actor_user_id) REFERENCES sys_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_batch (
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 archive_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 state VARCHAR(24) NOT NULL, quantity_policy VARCHAR(16) NOT NULL, started_by BIGINT NOT NULL, created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_auxiliary (
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_sheet VARCHAR(128) NOT NULL, source_row INT NOT NULL, raw_record JSON NOT NULL,
 PRIMARY KEY(source_sha256,source_sheet,source_row),
 CONSTRAINT fk_history_aux_batch FOREIGN KEY(source_sha256) REFERENCES history_import_batch(source_sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_asset (
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_sheet VARCHAR(128) NOT NULL, anchor_index INT NOT NULL, source_row INT NOT NULL,
 asset_kind VARCHAR(16) NOT NULL, source_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 anchor_json JSON NOT NULL, workorder_id BIGINT NULL, artwork_id BIGINT NULL,
 reference_key VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NULL,
 state VARCHAR(16) NOT NULL, error_code VARCHAR(128) NULL,
 PRIMARY KEY(source_sha256,source_sheet,anchor_index),
 UNIQUE KEY uk_history_asset_artwork(artwork_id),
 CONSTRAINT fk_history_asset_batch FOREIGN KEY(source_sha256) REFERENCES history_import_batch(source_sha256),
 CONSTRAINT fk_history_asset_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT fk_history_asset_artwork FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS history_import_audit (
 audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 actor_user_id BIGINT NOT NULL, action VARCHAR(32) NOT NULL, details_json JSON NOT NULL, created_at DATETIME NOT NULL,
 CONSTRAINT fk_history_audit_batch FOREIGN KEY(source_sha256) REFERENCES history_import_batch(source_sha256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- Batch progress isolated evidence tables (20261116_02)
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS badge_progress_upload (
 upload_id VARCHAR(36) NOT NULL PRIMARY KEY,
 actor_user_id BIGINT NOT NULL,
 request_hash CHAR(64) NOT NULL,
 source_kind VARCHAR(32) NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) NOT NULL,
 size_bytes BIGINT NOT NULL,
 width_px INT NOT NULL,
 height_px INT NOT NULL,
 external_processing_consent TINYINT(1) NOT NULL DEFAULT 0,
 analysis_state VARCHAR(32) NOT NULL DEFAULT 'STAGED',
 analysis_reason VARCHAR(1000) NULL,
 analysis_json MEDIUMTEXT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_progress_upload_actor(actor_user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_progress_item (
 item_id VARCHAR(36) NOT NULL PRIMARY KEY,
 upload_id VARCHAR(36) NOT NULL,
 actor_user_id BIGINT NOT NULL,
 original_filename VARCHAR(255) NOT NULL,
 design_no VARCHAR(128) NULL,
 identification_source VARCHAR(32) NOT NULL,
 suggestion_json MEDIUMTEXT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_progress_item_upload(upload_id),
 KEY idx_progress_item_design(design_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_progress_operation (
 operation_id VARCHAR(36) NOT NULL PRIMARY KEY,
 actor_user_id BIGINT NOT NULL,
 item_id VARCHAR(36) NOT NULL,
 action_name VARCHAR(24) NOT NULL,
 request_hash CHAR(64) NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 attempt_no INT NOT NULL,
 expected_version BIGINT NOT NULL,
 response_json MEDIUMTEXT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_progress_operation_item(item_id,action_name),
 KEY idx_progress_operation_order(workorder_id,stage_id,attempt_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_stage_evidence (
 evidence_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 item_id VARCHAR(36) NOT NULL,
 upload_id VARCHAR(36) NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 attempt_no INT NOT NULL,
 kind VARCHAR(32) NOT NULL,
 reference_evidence_id BIGINT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) NOT NULL,
 size_bytes BIGINT NOT NULL,
 regions_json TEXT NULL,
 processing_method VARCHAR(32) NOT NULL,
 operation_id VARCHAR(36) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_stage_evidence_operation(operation_id),
 KEY idx_stage_evidence_order(workorder_id,stage_id,attempt_no,kind),
 KEY idx_stage_evidence_upload(upload_id),
 KEY idx_stage_evidence_reference(reference_evidence_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- Private current-round photographs; does not initialize flows or change production state.
CREATE TABLE IF NOT EXISTS badge_order_stage_photo (
 photo_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 attempt_no INT NOT NULL,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(255) NOT NULL,
 mime_type VARCHAR(64) NOT NULL,
 sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 size_bytes BIGINT NOT NULL,
 width_px INT NOT NULL,
 height_px INT NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 replacement TINYINT NOT NULL DEFAULT 0,
 mould_slot VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  remark VARCHAR(500) DEFAULT NULL,
 UNIQUE KEY uk_stage_photo_operation(operation_id),
 UNIQUE KEY uk_stage_photo_storage(storage_key),
 KEY idx_stage_photo_round(workorder_id,stage_id,attempt_no,photo_id),
 KEY idx_stage_photo_mould_slot(workorder_id,stage_id,attempt_no,mould_slot,photo_id),
 CONSTRAINT fk_stage_photo_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT fk_stage_photo_stage FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Gallery removals preserve the original evidence and file for audit.
CREATE TABLE IF NOT EXISTS mes_stamping_inspection_photo (
    photo_id BIGINT NOT NULL PRIMARY KEY,
    batch_no VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    CONSTRAINT fk_stamping_inspection_photo FOREIGN KEY (photo_id)
        REFERENCES badge_order_stage_photo(photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS badge_order_stage_photo_removal (
 photo_id BIGINT NOT NULL PRIMARY KEY,
 operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 removed_by BIGINT NOT NULL,
 removed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_stage_photo_removal_operation(operation_id),
 CONSTRAINT fk_stage_photo_removal_photo FOREIGN KEY(photo_id) REFERENCES badge_order_stage_photo(photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET NAMES utf8mb4;

-- Append-only review events; no production-flow changes or image storage.
CREATE TABLE IF NOT EXISTS badge_visual_annotation (
 annotation_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 event_key CHAR(64) NOT NULL,
 case_key CHAR(64) NOT NULL,
 item_id VARCHAR(36) NULL,
 label_scope VARCHAR(24) NOT NULL,
 source_kind VARCHAR(32) NOT NULL,
 source_id VARCHAR(80) NOT NULL,
 reference_kind VARCHAR(32) NOT NULL,
 reference_id VARCHAR(80) NOT NULL,
 workorder_id BIGINT NOT NULL,
 serial_no BIGINT NOT NULL,
 source_sha256 CHAR(64) NOT NULL,
 reference_sha256 CHAR(64) NOT NULL,
 review_status VARCHAR(24) NOT NULL,
 rationale TEXT NULL,
 label_source VARCHAR(32) NOT NULL,
 actor_user_id BIGINT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_visual_annotation_event(event_key),
 KEY idx_visual_annotation_source(source_sha256,serial_no),
 KEY idx_visual_annotation_case(case_key,annotation_id),
 KEY idx_visual_annotation_order(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SET NAMES utf8mb4;

-- Private review queue only. No changes to order, stage or flow state.
CREATE TABLE IF NOT EXISTS badge_recognition_review_task (
 task_id CHAR(36) NOT NULL PRIMARY KEY,
 created_by BIGINT NOT NULL,
 create_operation_id CHAR(36) NOT NULL,
 request_hash CHAR(64) NOT NULL,
 source_sha256 CHAR(64) NOT NULL,
 analysis_sha256 CHAR(64) NOT NULL,
 source_storage_key VARCHAR(80) NOT NULL,
 mime_type VARCHAR(32) NOT NULL,
 scene VARCHAR(60) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 roi_json TEXT NULL,
 original_media_sha256 CHAR(64) NULL,
 frame_time_ms BIGINT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
 version BIGINT NOT NULL DEFAULT 0,
 resolution_operation_id CHAR(36) NULL,
 resolution_request_hash CHAR(64) NULL,
 resolution_by BIGINT NULL,
 resolution_outcome VARCHAR(24) NULL,
 resolution_annotation_id BIGINT NULL,
 resolution_reason VARCHAR(500) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 resolved_at DATETIME NULL,
 UNIQUE KEY uk_recognition_task_create(created_by,create_operation_id),
 UNIQUE KEY uk_recognition_task_resolve(resolution_by,resolution_operation_id),
 KEY idx_recognition_task_owner_status(created_by,status,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Mould intake entries are independent of the production flow.
CREATE TABLE IF NOT EXISTS mes_mould_intake (
    intake_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_key VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    order_no VARCHAR(128) NOT NULL,
    serial_no VARCHAR(18) NULL,
    design_no VARCHAR(128) NULL,
    review_status VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    reviewed_by BIGINT NULL,
    reviewer VARCHAR(64) NULL,
    reviewed_at DATETIME NULL,
    review_note VARCHAR(500) NULL,
    source VARCHAR(12) NOT NULL,
    workorder_id BIGINT NULL,
    created_by BIGINT NOT NULL,
    operator VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mould_intake_order_key(order_key),
    UNIQUE KEY uk_mould_intake_workorder(workorder_id),
    KEY idx_mould_intake_review(review_status,intake_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;



SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_person (
    person_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    person_name VARCHAR(64) NOT NULL,
    aliases VARCHAR(512) NOT NULL DEFAULT '',
    active TINYINT(1) NOT NULL DEFAULT 1,
    UNIQUE KEY uk_print_person_name (person_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_import (
    import_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    file_hash CHAR(64) NOT NULL,
    filename VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_import_hash (file_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_import_row (
    row_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    import_id BIGINT NOT NULL,
    source_json MEDIUMTEXT NOT NULL,
    classification VARCHAR(16) NOT NULL,
    reason VARCHAR(512) NULL,
    assignment_id BIGINT NULL,
    resolved_by BIGINT NULL,
    resolved_at DATETIME NULL,
    KEY idx_print_import_row (import_id,row_id),
    KEY idx_print_import_classification (classification),
    CONSTRAINT fk_print_import_row FOREIGN KEY (import_id) REFERENCES mes_print_import(import_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_assignment (
    assignment_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    record_key CHAR(64) NOT NULL,
    workorder_id BIGINT NOT NULL,
    related_workorder_id BIGINT NULL,
    design_no VARCHAR(128) NOT NULL,
    person_id BIGINT NOT NULL,
    source_date DATE NULL,
    batch VARCHAR(80) NOT NULL DEFAULT '',
    product_version VARCHAR(64) NOT NULL DEFAULT '',
    part VARCHAR(96) NOT NULL DEFAULT '',
    print_position VARCHAR(128) NOT NULL DEFAULT '',
    notes VARCHAR(2000) NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_assignment_key (record_key),
    KEY idx_print_assignment_order (workorder_id),
    KEY idx_print_dispatch_person_date (person_id,source_date),
    KEY idx_print_dispatch_date (source_date,assignment_id),
    CONSTRAINT fk_print_assignment_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_print_assignment_related FOREIGN KEY (related_workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_print_assignment_person FOREIGN KEY (person_id) REFERENCES mes_print_person(person_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_task (
    task_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    assignment_id BIGINT NOT NULL,
    color_raw VARCHAR(128) NOT NULL,
    color_display VARCHAR(128) NOT NULL,
    color_key VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    production_type VARCHAR(16) NOT NULL,
    task_status VARCHAR(16) NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    target_qty BIGINT NULL,
    completed_qty BIGINT NOT NULL DEFAULT 0,
    started_at DATETIME NULL,
    completed_at DATETIME NULL,
    due_date DATE NULL,
    UNIQUE KEY uk_print_task (assignment_id,color_key,production_type),
    KEY idx_print_task_queue (task_status,production_type,assignment_id),
    CONSTRAINT fk_print_task_assignment FOREIGN KEY (assignment_id) REFERENCES mes_print_assignment(assignment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_order_state (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    print_status VARCHAR(16) NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_print_state_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_artwork_cover (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    artwork_id BIGINT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_print_cover_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_print_cover_artwork FOREIGN KEY (artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_operation (
    operator_id BIGINT NOT NULL,
    operation_id CHAR(36) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    receipt_count INT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (operator_id,operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_event (
    event_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    operator_id BIGINT NOT NULL,
    operator_name VARCHAR(64) NOT NULL,
    person_id BIGINT NOT NULL,
    person_name VARCHAR(64) NOT NULL,
    color_raw VARCHAR(128) NOT NULL,
    production_type VARCHAR(16) NOT NULL,
    product_version VARCHAR(64) NOT NULL,
    batch VARCHAR(80) NOT NULL,
    event_type VARCHAR(24) NOT NULL,
    old_status VARCHAR(16) NULL,
    new_status VARCHAR(16) NOT NULL,
    quantity_delta BIGINT NOT NULL DEFAULT 0,
    started_at DATETIME NULL,
    completed_at DATETIME NULL,
    remark VARCHAR(1000) NULL,
    occurred_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_print_event_task (task_id,event_id),
    KEY idx_print_event_operator (occurred_at,operator_id),
    CONSTRAINT fk_print_event_task FOREIGN KEY (task_id) REFERENCES mes_print_task(task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_screen (
    screen_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    root_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    path_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    relative_path VARCHAR(1024) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no INT UNSIGNED NOT NULL,
    size_bytes BIGINT NOT NULL,
    modified_millis BIGINT NOT NULL,
    preview_kind VARCHAR(12) NOT NULL,
    page_count INT UNSIGNED NOT NULL DEFAULT 0,
    design_no VARCHAR(128) COLLATE utf8mb4_bin NULL,
    color_key VARCHAR(128) COLLATE utf8mb4_bin NULL,
    active TINYINT(1) NOT NULL DEFAULT 1,
    live_path CHAR(64) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (IF(active=1,path_key,NULL)) STORED,
    indexed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_screen_bytes(path_key,sha256),
    UNIQUE KEY uk_print_screen_version(path_key,version_no),
    UNIQUE KEY uk_print_screen_live(live_path),
    KEY idx_print_screen_match(root_key,active,design_no,color_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_task_screen (
    task_id BIGINT NOT NULL,
    screen_id BIGINT NOT NULL,
    linked_by BIGINT NULL,
    linked_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (task_id,screen_id),
    CONSTRAINT fk_print_screen_task FOREIGN KEY (task_id) REFERENCES mes_print_task(task_id),
    CONSTRAINT fk_print_screen_version FOREIGN KEY (screen_id) REFERENCES mes_print_screen(screen_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_order_photo (
    photo_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    storage_key VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mime_type VARCHAR(32) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    created_by BIGINT NOT NULL,
    operator_name VARCHAR(64) NOT NULL,
    remark VARCHAR(500) NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_order_photo_operation (created_by,operation_id),
    UNIQUE KEY uk_print_order_photo_storage (storage_key),
    KEY idx_print_order_photo_order (workorder_id,photo_id),
    CONSTRAINT fk_print_order_photo_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Classified printing photos retain their original attachment and link to each confirmed order.
CREATE TABLE IF NOT EXISTS mes_print_order_photo_detail (
    photo_id BIGINT NOT NULL PRIMARY KEY,
    entry_workorder_id BIGINT NOT NULL,
    production_type VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    design_mode VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    capture_batch_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    design_count SMALLINT UNSIGNED NOT NULL,
    recognition_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recognized_designs TEXT NOT NULL,
    backup_key VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    backup_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_print_photo_backup (backup_key),
    KEY idx_print_photo_batch (capture_batch_id,photo_id),
    CONSTRAINT fk_print_photo_detail FOREIGN KEY (photo_id) REFERENCES mes_print_order_photo(photo_id),
    CONSTRAINT fk_print_photo_detail_entry FOREIGN KEY (entry_workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT chk_print_photo_production_type CHECK (production_type IN ('SAMPLE','BULK')),
    CONSTRAINT chk_print_photo_design_mode CHECK ((design_mode='SINGLE' AND design_count=1) OR (design_mode='MULTI' AND design_count BETWEEN 1 AND 30)),
    CONSTRAINT chk_print_photo_recognition CHECK (recognition_status IN ('NOT_RUN','OK','NO_MATCH','UNAVAILABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_order_photo_target (
    photo_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    serial_no VARCHAR(20) NULL,
    workorder_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (photo_id,workorder_id),
    UNIQUE KEY uk_print_photo_design (photo_id,design_no),
    KEY idx_print_photo_target_order (workorder_id,photo_id),
    CONSTRAINT fk_print_photo_target_detail FOREIGN KEY (photo_id) REFERENCES mes_print_order_photo_detail(photo_id),
    CONSTRAINT fk_print_photo_target_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_photo_type_preference (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    production_type VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    updated_by BIGINT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_print_photo_type_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT chk_print_photo_pref_type CHECK (production_type IN ('SAMPLE','BULK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Coloring workbench v2: independent data source with dedicated /api/coloring namespace.
CREATE TABLE IF NOT EXISTS mes_coloring_job (
    job_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NULL,
    order_no VARCHAR(64) NOT NULL,
    design_no VARCHAR(128) NULL,
    style_name VARCHAR(255) NULL,
    model VARCHAR(128) NULL,
    batch_no VARCHAR(96) NOT NULL,
    source_type VARCHAR(24) NOT NULL DEFAULT 'SCAN',
    source_record_id VARCHAR(128) NOT NULL,
    qr_payload VARCHAR(2000) NULL,
    quantity INT NOT NULL,
    received_qty INT NULL,
    color_name VARCHAR(128) NULL,
    color_code VARCHAR(128) NULL,
    remark VARCHAR(1000) NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'WAIT_RECEIVE',
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (job_id),
    UNIQUE KEY uk_coloring_job_source (source_type, source_record_id),
    KEY idx_coloring_job_order (workorder_id),
    KEY idx_coloring_job_status (status, created_at),
    CONSTRAINT fk_coloring_job_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT ck_coloring_job_qty CHECK (quantity > 0 AND (received_qty IS NULL OR received_qty > 0)),
    CONSTRAINT ck_coloring_job_status CHECK (status IN ('WAIT_RECEIVE','WAIT_ASSIGN','WAIT_INSPECT','WAIT_REPORT','REWORK','DONE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_assignment (
    assignment_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    worker_name VARCHAR(128) NOT NULL,
    quantity INT NOT NULL,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    voided TINYINT NOT NULL DEFAULT 0,
    voided_at DATETIME NULL,
    voided_by BIGINT NULL,
    updated_at DATETIME NULL,
    updated_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (assignment_id),
    UNIQUE KEY uk_coloring_assign_op (operation_id),
    KEY idx_coloring_assign_job (job_id, assignment_id),
    CONSTRAINT fk_coloring_assign_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_assign_qty CHECK (quantity > 0),
    CONSTRAINT ck_coloring_assign_name CHECK (CHAR_LENGTH(worker_name) BETWEEN 1 AND 128)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_assignment_log (
    log_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    assignment_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(16) NOT NULL,
    before_worker_name VARCHAR(128) NULL,
    before_quantity INT NULL,
    after_worker_name VARCHAR(128) NULL,
    after_quantity INT NULL,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (log_id),
    UNIQUE KEY uk_coloring_assign_log_op (operation_id),
    KEY idx_coloring_assign_log_job (job_id, log_id),
    CONSTRAINT fk_coloring_assign_log_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_assign_log_action CHECK (action IN ('EDIT','VOID'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_inspection (
    inspection_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    assignment_id BIGINT NULL COMMENT '对应的分工记录，空表示任务级旧记录',
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    passed_qty INT NOT NULL,
    rejected_qty INT NOT NULL DEFAULT 0,
    rework_qty INT NOT NULL DEFAULT 0,
    reason VARCHAR(1000) NULL,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (inspection_id),
    UNIQUE KEY uk_coloring_inspect_op_assignment (operation_id, assignment_id),
    KEY idx_coloring_inspect_job (job_id, inspection_id),
    KEY idx_coloring_inspect_assignment (assignment_id, inspection_id),
    CONSTRAINT fk_coloring_inspect_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT fk_coloring_inspect_assignment FOREIGN KEY (assignment_id) REFERENCES mes_coloring_assignment(assignment_id),
    CONSTRAINT ck_coloring_inspect_qty CHECK (passed_qty >= 0 AND rejected_qty >= 0 AND rework_qty >= 0
        AND rework_qty <= rejected_qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_report (
    report_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    inspection_id BIGINT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL,
    flow_advanced TINYINT(1) NOT NULL DEFAULT 0,
    actor_user_id BIGINT NOT NULL,
    actor_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (report_id),
    UNIQUE KEY uk_coloring_report_op (operation_id),
    UNIQUE KEY uk_coloring_report_inspect (inspection_id),
    KEY idx_coloring_report_job (job_id),
    CONSTRAINT fk_coloring_report_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT fk_coloring_report_inspect FOREIGN KEY (inspection_id) REFERENCES mes_coloring_inspection(inspection_id),
    CONSTRAINT ck_coloring_report_qty CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- Plating workbench tables (from task/plating-release-20261201).
CREATE TABLE IF NOT EXISTS mes_plating_dispatch (
 dispatch_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_no VARCHAR(32) NOT NULL,
 stage_key VARCHAR(12) NOT NULL,
 parent_dispatch_id BIGINT NULL,
 source_resolution_id BIGINT NULL,
 supplier_name VARCHAR(120) NOT NULL,
 sent_at DATETIME NOT NULL,
 expected_return_at DATETIME NULL,
 status VARCHAR(24) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_dispatch_no (dispatch_no),
 UNIQUE KEY uk_plating_dispatch_operation (operation_id),
 KEY idx_plating_dispatch_stage_status (stage_key,status,dispatch_id),
 KEY idx_plating_dispatch_parent (parent_dispatch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_dispatch_line (
 dispatch_line_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 stage_id BIGINT NOT NULL,
 stage_attempt_no INT NOT NULL,
 stage_version BIGINT NOT NULL,
 sent_quantity BIGINT NOT NULL,
 source_batch VARCHAR(120) NOT NULL DEFAULT '',
 source_batch_kind VARCHAR(16) NULL,
 source_batch_id BIGINT NULL,
 plating_color VARCHAR(120) NULL,
 batch_kind VARCHAR(12) NULL,
 outbound_seq INT NULL COMMENT '外发批次序号：同订单同电镀工序正常外发从1递增，补做为NULL不占号',
 is_remake TINYINT(1) NOT NULL DEFAULT 0,
 remake_parent_line_id BIGINT NULL,
 remake_resolution_id BIGINT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_dispatch_line_dispatch (dispatch_id,dispatch_line_id),
 KEY idx_plating_dispatch_line_order (workorder_id,stage_id),
 KEY idx_plating_line_source (source_batch_kind,source_batch_id),
 KEY idx_plating_line_outbound (workorder_id,stage_id,outbound_seq),
 KEY idx_plating_remake_parent (remake_parent_line_id),
 CONSTRAINT fk_plating_line_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id),
 CONSTRAINT fk_plating_line_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
 CONSTRAINT fk_plating_line_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_return (
 return_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 received_at DATETIME NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_return_operation (operation_id),
 KEY idx_plating_return_dispatch (dispatch_id,return_id),
 CONSTRAINT fk_plating_return_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_return_line (
 return_line_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 return_id BIGINT NOT NULL,
 dispatch_line_id BIGINT NOT NULL,
 source_return_line_id BIGINT NULL,
 replate_dispatch_id BIGINT NULL,
 is_replate TINYINT(1) NOT NULL DEFAULT 0,
 quantity BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_return_line_batch (return_id,return_line_id),
 KEY idx_plating_return_line_dispatch (dispatch_line_id,is_replate),
 KEY idx_plating_return_line_replate (source_return_line_id,is_replate),
 KEY idx_plating_replate_return (replate_dispatch_id),
 CONSTRAINT fk_plating_return_line_return FOREIGN KEY (return_id) REFERENCES mes_plating_return(return_id),
 CONSTRAINT fk_plating_return_line_dispatch_line FOREIGN KEY (dispatch_line_id) REFERENCES mes_plating_dispatch_line(dispatch_line_id),
 CONSTRAINT fk_plating_return_line_source FOREIGN KEY (source_return_line_id) REFERENCES mes_plating_return_line(return_line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_inspection (
 inspection_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 return_line_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 qualified_quantity BIGINT NOT NULL,
 replate_quantity BIGINT NOT NULL,
 defect_quantity BIGINT NOT NULL,
 remark VARCHAR(500) NOT NULL DEFAULT '',
 inspected_at DATETIME NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_inspection_line (return_line_id,inspection_id),
 KEY idx_plating_inspection_operation (operation_id),
 CONSTRAINT fk_plating_inspection_return_line FOREIGN KEY (return_line_id) REFERENCES mes_plating_return_line(return_line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_handoff (
 handoff_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 return_id BIGINT NOT NULL,
 handoff_at DATETIME NOT NULL,
 next_stage_id BIGINT NOT NULL,
 next_stage_name VARCHAR(255) NOT NULL,
 next_receiver_id BIGINT NULL,
 status VARCHAR(24) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 confirmed_at DATETIME NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_handoff_operation (operation_id),
 KEY idx_plating_handoff_status (status,handoff_id),
 KEY idx_plating_handoff_dispatch (dispatch_id,handoff_id),
 CONSTRAINT fk_plating_handoff_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id),
 CONSTRAINT fk_plating_handoff_return FOREIGN KEY (return_id) REFERENCES mes_plating_return(return_id),
 CONSTRAINT fk_plating_handoff_next_stage FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_handoff_line (
 handoff_line_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 handoff_id BIGINT NOT NULL,
 inspection_id BIGINT NULL,
 coat_return_line_id BIGINT NULL,
 quantity BIGINT NOT NULL,
 received_quantity BIGINT NOT NULL DEFAULT 0,
 receiver_remark VARCHAR(500) NOT NULL DEFAULT '',
 received_by BIGINT NULL,
 received_at DATETIME NULL,
 KEY idx_plating_handoff_line_batch (handoff_id,handoff_line_id),
 KEY idx_plating_handoff_line_inspection (inspection_id,handoff_id),
 CONSTRAINT fk_plating_handoff_line_handoff FOREIGN KEY (handoff_id) REFERENCES mes_plating_handoff(handoff_id),
 CONSTRAINT fk_plating_handoff_line_inspection FOREIGN KEY (inspection_id) REFERENCES mes_plating_inspection(inspection_id),
 KEY idx_coat_handoff_lot (coat_return_line_id),
 CONSTRAINT fk_coat_handoff_lot FOREIGN KEY (coat_return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 CONSTRAINT chk_coat_handoff_source CHECK (inspection_id IS NOT NULL OR coat_return_line_id IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_shortage_resolution (
 resolution_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_line_id BIGINT NOT NULL,
 resolution_type VARCHAR(16) NOT NULL,
 settled_quantity BIGINT NOT NULL DEFAULT 0,
 confirmed_no_more_supply TINYINT(1) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 status VARCHAR(16) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_shortage_operation (operation_id),
 KEY idx_plating_shortage_line (dispatch_line_id,resolution_id),
 CONSTRAINT fk_plating_shortage_line FOREIGN KEY (dispatch_line_id) REFERENCES mes_plating_dispatch_line(dispatch_line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_correction (
 correction_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 record_type VARCHAR(24) NOT NULL,
 record_id BIGINT NOT NULL,
 field_name VARCHAR(64) NOT NULL,
 old_value VARCHAR(1000) NOT NULL,
 new_value VARCHAR(1000) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(24) NOT NULL,
 handoff_id BIGINT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 confirmed_by BIGINT NULL,
 confirmed_at DATETIME NULL,
 confirmation_reason VARCHAR(500) NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_correction_operation (operation_id),
 KEY idx_plating_correction_pending (status,correction_id),
 CONSTRAINT fk_plating_correction_handoff FOREIGN KEY (handoff_id) REFERENCES mes_plating_handoff(handoff_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_exception_decision (
 decision_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 inspection_id BIGINT NOT NULL,
 note VARCHAR(500) NOT NULL,
 created_by BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_exception_decision_operation (operation_id),
 KEY idx_plating_exception_decision_inspection (inspection_id,decision_id),
 CONSTRAINT fk_plating_exception_decision_inspection FOREIGN KEY (inspection_id) REFERENCES mes_plating_inspection(inspection_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_return_photo (
 photo_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 return_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 storage_key VARCHAR(128) NOT NULL,
 mime_type VARCHAR(32) NOT NULL,
 size_bytes BIGINT NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_return_photo_operation (operation_id),
 KEY idx_plating_return_photo_batch (return_id,photo_id),
 CONSTRAINT fk_plating_return_photo_return FOREIGN KEY (return_id) REFERENCES mes_plating_return(return_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_event (
 event_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 dispatch_id BIGINT NOT NULL,
 entity_type VARCHAR(24) NOT NULL,
 entity_id VARCHAR(40) NOT NULL,
 event_type VARCHAR(40) NOT NULL,
 details_json MEDIUMTEXT NOT NULL,
 actor_id BIGINT NOT NULL,
 actor_name VARCHAR(64) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_plating_event_dispatch (dispatch_id,event_id),
 KEY idx_plating_event_entity (entity_type,entity_id,event_id),
 CONSTRAINT fk_plating_event_dispatch FOREIGN KEY (dispatch_id) REFERENCES mes_plating_dispatch(dispatch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_plating_operation (
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 actor_id BIGINT NOT NULL,
 payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 result_json MEDIUMTEXT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_coloring_progress (
    progress_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    workshop_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workshop_name VARCHAR(255) NOT NULL,
    stage_id BIGINT NULL,
    completed TINYINT NOT NULL DEFAULT 0,
    completed_at DATETIME NULL,
    completed_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (progress_id),
    UNIQUE KEY uk_coloring_progress_node (job_id, workshop_code),
    KEY idx_coloring_progress_job (job_id),
    CONSTRAINT fk_coloring_progress_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_coloring_progress_photo (
    photo_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    progress_id BIGINT NULL,
    workshop_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    storage_key VARCHAR(255) NOT NULL,
    mime_type VARCHAR(64) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    width_px INT NOT NULL,
    height_px INT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    inspection_id BIGINT NULL,
    assignment_id BIGINT NULL,
    stage_photo_id BIGINT NULL,
    replaced_by BIGINT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    removed_at DATETIME NULL,
    removed_by BIGINT NULL,
    PRIMARY KEY (photo_id),
    UNIQUE KEY uk_coloring_photo_operation (operation_id),
    KEY idx_coloring_photo_job (job_id, workshop_code),
    KEY idx_coloring_photo_inspection (job_id, inspection_id),
    KEY idx_coloring_photo_assignment (inspection_id, assignment_id),
    CONSTRAINT fk_coloring_photo_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT fk_coloring_photo_progress FOREIGN KEY (progress_id) REFERENCES mes_coloring_progress(progress_id),
    CONSTRAINT fk_coloring_photo_assignment FOREIGN KEY (assignment_id) REFERENCES mes_coloring_assignment(assignment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Explicit material scope and reviewed batches for the N005 stamping station.
CREATE TABLE IF NOT EXISTS mes_stamping_order (
    workorder_id BIGINT NOT NULL,
    iron_quantity INT NOT NULL,
    material_group ENUM('IRON','ALLOY','OTHER') CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'IRON',
    PRIMARY KEY (workorder_id),
    KEY idx_stamping_material_group (material_group, workorder_id),
    CONSTRAINT fk_stamping_scope_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT ck_stamping_scope_quantity CHECK (iron_quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stamping_batch (
    batch_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    batch_no VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    expected_quantity INT NOT NULL,
    actual_quantity INT NOT NULL,
    photo_pass TINYINT NOT NULL,
    quantity_pass TINYINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    shortage_quantity INT NOT NULL,
    reviewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by BIGINT NOT NULL,
    next_stage_id BIGINT NULL,
    PRIMARY KEY (batch_id),
    UNIQUE KEY uk_stamping_stage_attempt_batch (stage_id, attempt_no, batch_no),
    KEY idx_stamping_batch_next (next_stage_id, stage_id, attempt_no),
    CONSTRAINT fk_stamping_batch_order FOREIGN KEY (workorder_id) REFERENCES mes_stamping_order(workorder_id),
    CONSTRAINT fk_stamping_batch_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT fk_stamping_batch_next_stage FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_stamping_batch_quantity_match CHECK (
        expected_quantity > 0 AND actual_quantity >= 0
        AND shortage_quantity = GREATEST(expected_quantity - actual_quantity, 0)
        AND quantity_pass = (expected_quantity = actual_quantity)
    ),
    CONSTRAINT ck_stamping_batch_decision CHECK (
        photo_pass IN (0, 1) AND (
            (photo_pass = 1 AND quantity_pass = 1 AND next_stage_id IS NOT NULL)
            OR ((photo_pass = 0 OR quantity_pass = 0) AND next_stage_id IS NULL AND CHAR_LENGTH(TRIM(reason)) > 0)
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_production_movement (
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    operation_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workorder_id BIGINT NOT NULL,
    quantity INT UNSIGNED NOT NULL,
    actor_id BIGINT NOT NULL,
    recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (stage_id, attempt_no, operation_id),
    CHECK (quantity > 0),
    FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


CREATE TABLE IF NOT EXISTS mes_packaging_qc_batch (
    batch_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    batch_no VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    expected_quantity INT NOT NULL,
    actual_quantity INT NOT NULL,
    photo_pass TINYINT NOT NULL,
    quantity_pass TINYINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    reviewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by BIGINT NOT NULL,
    next_stage_id BIGINT NULL,
    PRIMARY KEY (batch_id),
    rejected_quantity INT NULL,
    source_batch_id BIGINT NULL,
    release_kind VARCHAR(8) NULL,
    final_photo_id BIGINT NULL,
    review_version BIGINT NULL,
    UNIQUE KEY uk_packaging_final_photo (final_photo_id),
    UNIQUE KEY uk_packaging_qc_release (source_batch_id,release_kind),
    CONSTRAINT fk_packaging_qc_source FOREIGN KEY (source_batch_id) REFERENCES mes_packaging_qc_batch(batch_id),
    CONSTRAINT ck_packaging_qc_rejected CHECK (rejected_quantity IS NULL OR
        (rejected_quantity BETWEEN 0 AND actual_quantity AND (photo_pass=0 OR rejected_quantity=0))),
    CONSTRAINT ck_packaging_qc_release CHECK (
        (source_batch_id IS NULL AND release_kind IS NULL) OR
        (source_batch_id IS NOT NULL AND release_kind IS NOT NULL AND release_kind IN ('INITIAL','RECHECK')
          AND photo_pass=1 AND quantity_pass=1)),
    UNIQUE KEY uk_packaging_qc_stage_attempt_batch (stage_id, attempt_no, batch_no),
    CONSTRAINT fk_packaging_qc_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_packaging_qc_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT fk_packaging_qc_next_stage FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_packaging_qc_quantity CHECK (expected_quantity > 0 AND actual_quantity >= 0
        AND quantity_pass = (actual_quantity = expected_quantity)),
    CONSTRAINT ck_packaging_qc_decision CHECK (photo_pass IN (0, 1) AND (
        (photo_pass = 1 AND quantity_pass = 1)
        OR (next_stage_id IS NULL AND CHAR_LENGTH(TRIM(reason)) > 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- Plating workshop ledger, coating intake and handoff
CREATE TABLE IF NOT EXISTS mes_plating_replate_dispatch (
 replate_dispatch_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_return_line_id BIGINT NOT NULL,
 target_type VARCHAR(24) NOT NULL,
 supplier_name VARCHAR(120) NULL,
 quantity BIGINT NOT NULL,
 sent_at DATETIME NOT NULL,
 expected_return_at DATETIME NULL,
 actor_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_replate_dispatch_op (operation_id),
 KEY idx_plating_replate_dispatch_source (source_return_line_id,replate_dispatch_id),
 CONSTRAINT fk_plating_replate_dispatch_source FOREIGN KEY (source_return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 CONSTRAINT chk_plating_replate_target CHECK ((target_type='INTERNAL' AND supplier_name IS NULL) OR
     (target_type IN ('ORIGINAL_SUPPLIER','OTHER_SUPPLIER') AND supplier_name IS NOT NULL)),
 CONSTRAINT chk_plating_replate_qty CHECK (quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_handoff_review (
 review_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 handoff_line_id BIGINT NOT NULL,
 discrepancy_quantity BIGINT NOT NULL,
 note VARCHAR(500) NOT NULL,
 actor_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_plating_handoff_review_op (operation_id),
 KEY idx_plating_handoff_review_line (handoff_line_id,review_id),
 CONSTRAINT fk_plating_handoff_review_line FOREIGN KEY (handoff_line_id) REFERENCES mes_plating_handoff_line(handoff_line_id),
 CONSTRAINT chk_plating_handoff_review_qty CHECK (discrepancy_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_route_confirmation (
 stage_id BIGINT NOT NULL PRIMARY KEY,
 next_stage_id BIGINT NOT NULL,
 actor_id BIGINT NOT NULL,
 note VARCHAR(500) NOT NULL,
 confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT fk_plating_confirmed_route_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
 CONSTRAINT fk_plating_confirmed_route_next FOREIGN KEY (next_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_request (
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    request_route VARCHAR(160) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    receipt_json MEDIUMTEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_plating_scan_review (
    review_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    stage_key VARCHAR(12) NOT NULL,
    lane VARCHAR(16) NOT NULL,
    batch_code VARCHAR(120) NOT NULL,
    plating_color VARCHAR(120) NOT NULL DEFAULT '',
    reason VARCHAR(500) NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_plating_scan_review_stage (stage_key, review_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_route (
 source_stage_id BIGINT PRIMARY KEY,
 target_stage_id BIGINT NOT NULL,
 check_mode VARCHAR(12) NOT NULL,
 arrival_only TINYINT NOT NULL DEFAULT 0,
 allow_split TINYINT NOT NULL DEFAULT 0,
 actor_id BIGINT NOT NULL,
 basis VARCHAR(500) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_coat_target(target_stage_id),
 FOREIGN KEY(source_stage_id) REFERENCES badge_order_stage(stage_id),
 FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_receipt (
 receipt_id BIGINT PRIMARY KEY AUTO_INCREMENT,
 return_line_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 check_result VARCHAR(16) NOT NULL,
 pass_quantity BIGINT NOT NULL,
 exception_quantity BIGINT NOT NULL DEFAULT 0,
 package_code VARCHAR(120) NOT NULL DEFAULT '',
 hold_package_code VARCHAR(120) NOT NULL DEFAULT '',
 already_processed TINYINT NOT NULL DEFAULT 0,
 status VARCHAR(24) NOT NULL,
 location VARCHAR(160) NOT NULL DEFAULT '',
 basis VARCHAR(500) NOT NULL,
 actual_at DATETIME NOT NULL,
 entered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actor_id BIGINT NOT NULL,
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 UNIQUE KEY uk_coat_receipt_operation(operation_id),
 KEY idx_coat_receipt_lot(return_line_id,receipt_id),
 FOREIGN KEY(return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 CHECK(quantity>0 AND pass_quantity BETWEEN 0 AND quantity AND exception_quantity BETWEEN 0 AND quantity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_allocation (
 receipt_id BIGINT NOT NULL,
 handoff_line_id BIGINT NOT NULL,
 quantity BIGINT NOT NULL,
 PRIMARY KEY(receipt_id,handoff_line_id),
 FOREIGN KEY(receipt_id) REFERENCES mes_coat_receipt(receipt_id),
 FOREIGN KEY(handoff_line_id) REFERENCES mes_plating_handoff_line(handoff_line_id),
 CHECK(quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_event (
 event_id BIGINT PRIMARY KEY AUTO_INCREMENT,
 return_line_id BIGINT NOT NULL,
 receipt_id BIGINT NULL,
 event_type VARCHAR(24) NOT NULL,
 quantity BIGINT NOT NULL,
 actual_at DATETIME NOT NULL,
 entered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actor_id BIGINT NOT NULL,
 actor_name VARCHAR(64) NOT NULL,
 basis VARCHAR(500) NOT NULL,
 evidence_type VARCHAR(24) NOT NULL DEFAULT '',
 evidence_ref VARCHAR(120) NULL,
 location VARCHAR(160) NOT NULL DEFAULT '',
 operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 KEY idx_coat_event_lot(return_line_id,event_id),
 KEY idx_coat_event_receipt(receipt_id,event_type),
 FOREIGN KEY(return_line_id) REFERENCES mes_plating_return_line(return_line_id),
 FOREIGN KEY(receipt_id) REFERENCES mes_coat_receipt(receipt_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_proof_photo (
    event_id BIGINT NOT NULL,
    photo_id BIGINT NOT NULL,
    PRIMARY KEY (event_id,photo_id),
    UNIQUE KEY uk_coat_proof_stage_photo (photo_id),
    CONSTRAINT fk_coat_proof_photo_event FOREIGN KEY (event_id) REFERENCES mes_coat_event (event_id),
    CONSTRAINT fk_coat_proof_photo_stage_photo FOREIGN KEY (photo_id) REFERENCES badge_order_stage_photo (photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coat_unmatched_arrival (
    review_id BIGINT NOT NULL PRIMARY KEY,
    quantity INT NOT NULL,
    location VARCHAR(120) NOT NULL,
    actual_at DATETIME NOT NULL,
    FOREIGN KEY (review_id) REFERENCES mes_plating_scan_review(review_id),
    CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_design_snapshot (
    snapshot_id TINYINT NOT NULL,
    range_start DATE NOT NULL,
    range_end DATE NOT NULL,
    captured_at DATETIME NOT NULL,
    rows_json JSON NOT NULL,
    PRIMARY KEY (snapshot_id),
    CONSTRAINT ck_coloring_design_snapshot_id CHECK (snapshot_id = 1),
    CONSTRAINT ck_coloring_design_snapshot_range CHECK (range_start <= range_end),
    CONSTRAINT ck_coloring_design_snapshot_rows CHECK (JSON_TYPE(rows_json) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stamping_mould_receipt (
    receipt_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_sets INT NOT NULL,
    appearance_passed TINYINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    received_by BIGINT NOT NULL,
    received_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (receipt_id),
    UNIQUE KEY uk_stamping_mould_operation (workorder_id, operation_id),
    KEY idx_stamping_mould_attempt (stage_id, attempt_no, receipt_id),
    CONSTRAINT fk_stamping_mould_order FOREIGN KEY (workorder_id) REFERENCES mes_stamping_order(workorder_id),
    CONSTRAINT fk_stamping_mould_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_stamping_mould_receipt CHECK (
        attempt_no > 0 AND received_sets > 0 AND appearance_passed IN (0, 1)
        AND (appearance_passed = 1 OR CHAR_LENGTH(TRIM(reason)) > 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 上色环节的订单级反馈流与打样决策。
-- 反馈挂在工单(workorder_id)上，全工序共享同一条反馈流；
-- 打样决策记录客户确认做大货或放弃归档，保留原订单状态。
CREATE TABLE IF NOT EXISTS mes_coloring_feedback (
    feedback_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    job_id BIGINT NULL COMMENT '触发反馈的上色任务，可为空(订单级通用反馈)',
    source_record_id VARCHAR(64) NULL COMMENT '幂等键(操作ID)，重复提交不产生新反馈',
    source_stage VARCHAR(64) NOT NULL DEFAULT 'COLORING' COMMENT '发起工序代码',
    source_name VARCHAR(128) NOT NULL COMMENT '发起人姓名',
    direction VARCHAR(16) NOT NULL COMMENT 'TO_PREVIOUS=发给前方工序, TO_NEXT=发给后续工序',
    target_stage VARCHAR(64) NULL COMMENT '目标工序代码，可为空',
    content VARCHAR(2000) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (feedback_id),
    KEY idx_coloring_feedback_order (workorder_id, feedback_id),
    KEY idx_coloring_feedback_direction (workorder_id, direction),
    UNIQUE KEY uk_coloring_feedback_source (source_record_id),
    CONSTRAINT fk_coloring_feedback_workorder FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT ck_coloring_feedback_direction CHECK (direction IN ('TO_PREVIOUS','TO_NEXT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_coloring_sample_decision (
    decision_id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    operation_id VARCHAR(64) NOT NULL COMMENT '幂等键(操作ID)，重复提交不产生新决策',
    decision VARCHAR(24) NOT NULL COMMENT 'BULK=客户确认做大货, ABANDON=客户放弃归档',
    reason VARCHAR(1000) NULL COMMENT '放弃原因/备注',
    created_by BIGINT NOT NULL,
    created_name VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (decision_id),
    UNIQUE KEY uk_coloring_sample_decision_operation (operation_id),
    KEY idx_coloring_sample_decision_job (job_id, decision_id),
    KEY idx_coloring_sample_decision_order (workorder_id, decision_id),
    CONSTRAINT fk_coloring_sample_decision_job FOREIGN KEY (job_id) REFERENCES mes_coloring_job(job_id),
    CONSTRAINT ck_coloring_sample_decision CHECK (decision IN ('BULK','ABANDON'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_shipping_dispatch (
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    artwork_id BIGINT NOT NULL,
    carrier VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tracking_no VARCHAR(128) NOT NULL DEFAULT '',
    quantity_result VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity_difference INT NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    closed_by BIGINT NOT NULL,
    closed_at DATETIME NOT NULL COMMENT 'UTC',
    PRIMARY KEY (workorder_id),
    CONSTRAINT fk_shipping_dispatch_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_shipping_dispatch_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT fk_shipping_dispatch_artwork FOREIGN KEY (artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
    CONSTRAINT ck_shipping_carrier CHECK (carrier IN ('FEDEX','UPS')),
    CONSTRAINT ck_shipping_quantity CHECK ((quantity_result='ENOUGH' AND quantity_difference=0)
        OR (quantity_result IN ('SHORT','OVER') AND quantity_difference>0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_shipping_reminder (
    reminder_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    reminder_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    message VARCHAR(500) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL COMMENT 'UTC',
    PRIMARY KEY (reminder_id),
    UNIQUE KEY uk_shipping_reminder_stage_type (stage_id,attempt_no,reminder_type),
    KEY idx_shipping_reminder_order (workorder_id),
    CONSTRAINT fk_shipping_reminder_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_shipping_reminder_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_shipping_reminder_type CHECK (reminder_type IN ('QUANTITY','PAYMENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Isolated trial enrollment. Orders are never enrolled automatically.
CREATE TABLE IF NOT EXISTS mes_stage_exception_trial (
    workorder_id BIGINT NOT NULL PRIMARY KEY,
    enrolled_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stage_exception_case (
    case_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    source_stage_id BIGINT NULL,
    source_attempt_no INT NULL,
    target_stage_id BIGINT NOT NULL,
    target_attempt_no INT NOT NULL,
    original_quantity BIGINT NOT NULL,
    quantity BIGINT NOT NULL,
    original_reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    requested_by BIGINT NOT NULL,
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by BIGINT NULL,
    reviewed_at DATETIME NULL,
    review_reason VARCHAR(500) NULL,
    KEY idx_stage_exception_boundary (workorder_id,target_stage_id,target_attempt_no,kind,status),
    FOREIGN KEY (workorder_id) REFERENCES mes_stage_exception_trial(workorder_id),
    FOREIGN KEY (source_stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY (target_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stage_delivery_correction (
    correction_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    case_id BIGINT NOT NULL,
    workorder_id BIGINT NOT NULL,
    target_workorder_id BIGINT NOT NULL,
    old_quantity BIGINT NOT NULL,
    new_quantity BIGINT NOT NULL,
    old_reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    new_reference VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    requested_by BIGINT NOT NULL,
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    upstream_confirmed_by BIGINT NULL,
    downstream_confirmed_by BIGINT NULL,
    closed_at DATETIME NULL,
    KEY idx_stage_correction_order (workorder_id,status),
    KEY idx_stage_correction_target_order (target_workorder_id,status),
    FOREIGN KEY (case_id) REFERENCES mes_stage_exception_case(case_id),
    FOREIGN KEY (workorder_id) REFERENCES mes_stage_exception_trial(workorder_id),
    FOREIGN KEY (target_workorder_id) REFERENCES mes_stage_exception_trial(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_stage_exception_operation (
    audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(32) NOT NULL,
    record_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_stage_exception_operation (workorder_id,operation_id),
    FOREIGN KEY (workorder_id) REFERENCES mes_stage_exception_trial(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Preserve the identity of each real workbench receipt linked to the stage ledger.
CREATE TABLE IF NOT EXISTS mes_stage_exception_native_receipt (
    native_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    native_id BIGINT NOT NULL,
    case_id BIGINT NOT NULL,
    PRIMARY KEY (native_type,native_id),
    UNIQUE KEY uk_stage_exception_native_case (case_id),
    CONSTRAINT fk_stage_exception_native_case FOREIGN KEY (case_id) REFERENCES mes_stage_exception_case(case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Append-only decisions. One batch can be held, then reviewed without erasing its intake history.
CREATE TABLE IF NOT EXISTS mes_plating_intake (
    intake_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    source_batch VARCHAR(120) COLLATE utf8mb4_bin NOT NULL,
    quantity BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL DEFAULT '',
    actor_id BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_plating_intake_operation (operation_id),
    KEY idx_plating_intake_source (stage_id,attempt_no,source_batch,intake_id),
    KEY idx_plating_intake_history (workorder_id,intake_id),
    CONSTRAINT fk_plating_intake_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_plating_intake_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_plating_intake_qty CHECK (quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Production routes (20261216_01_production_routes.sql)
CREATE TABLE IF NOT EXISTS mes_route_template (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(80) NOT NULL,
    craft VARCHAR(16) NOT NULL,
    method VARCHAR(16) NOT NULL,
    needs_print TINYINT NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 0,
    active_key TINYINT GENERATED ALWAYS AS (IF(enabled=1,1,NULL)) STORED,
    version BIGINT NOT NULL DEFAULT 0,
    extras JSON NOT NULL,
    updated_by BIGINT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_mes_route_active (craft,method,needs_print,active_key),
    CHECK (needs_print IN (0,1) AND enabled IN (0,1)),
    CHECK (craft IN ('烤漆','仿珐琅') AND method IN ('压模','合金模'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_preset (
    name VARCHAR(40) NOT NULL PRIMARY KEY,
    created_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_order_route (
    workorder_id BIGINT PRIMARY KEY,
    craft VARCHAR(16) NULL,
    material VARCHAR(16) NULL,
    needs_print TINYINT NULL,
    reuse_mould TINYINT NOT NULL DEFAULT 0,
    mould_serial VARCHAR(64) NULL,
    template_id BIGINT NULL,
    template_version BIGINT NULL,
    source VARCHAR(16) NOT NULL,
    return_stage_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_mes_route_order FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_mes_route_template FOREIGN KEY(template_id) REFERENCES mes_route_template(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    original_status VARCHAR(32) NOT NULL,
    kind VARCHAR(12) NOT NULL,
    name VARCHAR(64) NULL,
    workshop_id BIGINT NULL,
    target_stage_id BIGINT NULL,
    reason VARCHAR(300) NOT NULL,
    applicant BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    pending_key BIGINT GENERATED ALWAYS AS (IF(status='PENDING',workorder_id,NULL)) STORED,
    reviewer BIGINT NULL,
    review_note VARCHAR(300) NULL,
    receiver_id BIGINT NULL,
    work_instruction VARCHAR(300) NULL,
    target_attempt_no INT NULL,
    returned_at DATETIME NULL,
    returned_by BIGINT NULL,
    return_quantity INT NULL,
    return_note VARCHAR(300) NULL,
    inspected_quantity INT NULL,
    defect_quantity INT NULL,
    rework_mode VARCHAR(12) NOT NULL DEFAULT 'WHOLE',
    original_order_id BIGINT NULL,
    inspection_photo_id BIGINT NULL,
    quality_check_id BIGINT NULL,
    coloring_job_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at DATETIME NULL,
    UNIQUE KEY uk_mes_pending_route (pending_key),
    UNIQUE KEY uk_route_quality_check (quality_check_id),
    KEY idx_mes_route_requests (workorder_id,status),
    CONSTRAINT fk_mes_request_order FOREIGN KEY(workorder_id) REFERENCES mes_order_route(workorder_id),
    CONSTRAINT fk_mes_request_stage FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_partial_rework_batch (
    workorder_id BIGINT PRIMARY KEY,
    root_order_id BIGINT NOT NULL,
    parent_order_id BIGINT NULL,
    request_id BIGINT NULL,
    batch_code VARCHAR(64) NOT NULL,
    quantity INT NOT NULL,
    state VARCHAR(16) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    merged_at DATETIME NULL,
    KEY idx_partial_rework_root (root_order_id,state),
    KEY idx_partial_rework_parent (parent_order_id),
    CONSTRAINT fk_partial_rework_workorder FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_partial_rework_root FOREIGN KEY(root_order_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_partial_rework_parent FOREIGN KEY(parent_order_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_partial_rework_request FOREIGN KEY(request_id) REFERENCES mes_route_request(id),
    CONSTRAINT chk_partial_rework_qty CHECK(quantity>0),
    CONSTRAINT chk_partial_rework_state CHECK(state IN ('ACTIVE','SPLIT','MERGED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_rework_receiver_change (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    request_id BIGINT NOT NULL,
    before_receiver_id BIGINT NULL,
    after_receiver_id BIGINT NOT NULL,
    reason VARCHAR(300) NOT NULL,
    changed_by BIGINT NOT NULL,
    changed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_rework_receiver_change_request (request_id,id),
    CONSTRAINT fk_rework_receiver_change_request FOREIGN KEY (request_id) REFERENCES mes_route_request(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_receipt (
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    sent INT NULL,
    got INT NULL,
    passed INT NULL,
    samples INT NULL,
    remark VARCHAR(300) NOT NULL DEFAULT '',
    status VARCHAR(10) NOT NULL,
    operator_id BIGINT NOT NULL,
    recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY(stage_id,attempt_no),
    CONSTRAINT fk_mes_route_receipt_stage FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_operation (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    workorder_id BIGINT NULL,
    actor BIGINT NOT NULL,
    action_name VARCHAR(20) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    summary VARCHAR(700) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_mes_route_operation (workorder_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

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

-- Versioned policy. No rule exists until a supervisor explicitly enables it.
CREATE TABLE IF NOT EXISTS mes_quality_policy (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NULL,
    start_after BIGINT NOT NULL,
    enabled TINYINT NOT NULL,
    strict_photos TINYINT NOT NULL,
    modes JSON NOT NULL,
    actor BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_quality_override(workorder_id),
    KEY idx_quality_activation(workorder_id, start_after, id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_quality_check (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    batch_key VARCHAR(200) NOT NULL,
    check_key CHAR(64) CHARACTER SET ascii NOT NULL,
    round_no INT NOT NULL,
    policy_id BIGINT NOT NULL,
    mode VARCHAR(12) NOT NULL,
    origin VARCHAR(12) NOT NULL,
    quantity INT NOT NULL,
    rejected INT NOT NULL,
    status VARCHAR(12) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    disposition VARCHAR(12) NOT NULL,
    target_stage_id BIGINT NULL,
    remark VARCHAR(300) NOT NULL,
    photo_key VARCHAR(80) NULL,
    photo_sha CHAR(64) CHARACTER SET ascii NULL,
    source_photo TINYINT NOT NULL DEFAULT 0,
    actor BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_quality_operation(operation_id),
    UNIQUE KEY uk_quality_round(check_key,round_no),
    KEY idx_quality_stage(stage_id,attempt_no,status),
    KEY idx_quality_target(target_stage_id,status),
    KEY idx_quality_inbox(status,id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(policy_id) REFERENCES mes_quality_policy(id),
    CHECK (quantity>0 AND rejected BETWEEN 0 AND quantity),
    CHECK (status IN ('PASS','OPEN','REPAIRED','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_quality_action (
    operation_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    check_id BIGINT NOT NULL,
    actor BIGINT NOT NULL,
    action_name VARCHAR(12) NOT NULL,
    target_stage_id BIGINT NOT NULL,
    remark VARCHAR(300) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(check_id) REFERENCES mes_quality_check(id),
    FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Apply after 20261216_02_quality_checks.sql. Existing inspections and approvals stay intact.
-- Actor, timestamp, check_id, action and reason belong to the linked append-only action.
CREATE TABLE IF NOT EXISTS mes_quality_recovery (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    original_disposition VARCHAR(12) NULL,
    assignee_id BIGINT NULL,
    external_no VARCHAR(80) NULL,
    approved_by VARCHAR(80) NULL,
    quantity INT NULL,
    source_json JSON NULL,
    UNIQUE KEY uk_quality_recovery_operation(operation_id),
    FOREIGN KEY(operation_id) REFERENCES mes_quality_action(operation_id),
    CHECK (quantity IS NULL OR quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A change of shift never rewrites who received or inspected a batch.
CREATE TABLE IF NOT EXISTS mes_workshop_handover (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL UNIQUE,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    handoff_id BIGINT NULL,
    from_user BIGINT NOT NULL,
    to_user BIGINT NOT NULL,
    authorized_by BIGINT NOT NULL,
    reason VARCHAR(300) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_shift_order(workorder_id,id),
    KEY idx_shift_stage(stage_id,attempt_no,handoff_id,id),
    KEY idx_shift_receipt(handoff_id,id),
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY (handoff_id) REFERENCES mes_plating_handoff(handoff_id),
    CHECK (from_user <> to_user)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Coordination is an independent audit trail. All timestamps use UTC.
CREATE TABLE IF NOT EXISTS mes_coordination_case (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    workshop_id BIGINT NOT NULL,
    source_workshop_id BIGINT NULL,
    department VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    supervisor_id BIGINT NOT NULL,
    supervisor_workshop_id BIGINT NULL,
    case_type VARCHAR(12) NOT NULL,
    case_status VARCHAR(12) NOT NULL,
    note VARCHAR(500) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    round_no INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    open_stage BIGINT GENERATED ALWAYS AS (IF(case_status='DONE',NULL,stage_id)) STORED,
    UNIQUE KEY uq_coord_active(open_stage,case_type),
    KEY ix_coord_actor(supervisor_id,case_status),
    KEY ix_coord_order(workorder_id),
    KEY ix_coord_age(case_status,updated_at),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    CHECK (created_by<>supervisor_id),
    CHECK (case_type IN ('FOLLOW','CHECK')),
    CHECK (case_status IN ('NEW','ACTIVE','ESCALATED','DONE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_coordination_task (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    case_id BIGINT NOT NULL,
    round_no INT NOT NULL,
    task_side VARCHAR(10) NOT NULL,
    user_id BIGINT NOT NULL,
    workshop_id BIGINT NOT NULL,
    instruction VARCHAR(500) NOT NULL,
    accepted_at DATETIME NULL,
    counted_at DATETIME NULL,
    qty INT NULL,
    note VARCHAR(500) NULL,
    UNIQUE KEY uq_coord_round_side(case_id,round_no,task_side),
    UNIQUE KEY uq_coord_round_user(case_id,round_no,user_id),
    KEY ix_coord_task(user_id,case_id,round_no),
    FOREIGN KEY(case_id) REFERENCES mes_coordination_case(id),
    CHECK (task_side IN ('SEND','RECEIVE')),
    CHECK (qty IS NULL OR qty>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mes_coordination_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    case_id BIGINT NOT NULL,
    round_no INT NOT NULL,
    action_code VARCHAR(16) NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    note VARCHAR(1000) NOT NULL,
    created_at DATETIME NOT NULL,
    request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    UNIQUE KEY uq_coord_request(actor_id,request_id),
    KEY ix_coord_history(case_id,id),
    FOREIGN KEY(case_id) REFERENCES mes_coordination_case(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 开单词典表结构（种子数据由迁移 20261217_02_order_dictionary.sql 写入）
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
  customer_number VARCHAR(64) NULL COMMENT '客户编号（客户分类选填）',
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
  UNIQUE KEY uk_order_dict_item_customer_number (category_code, customer_number),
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

-- Per-order box revisions are append-only. Empty revisions represent voided boxes.
CREATE TABLE IF NOT EXISTS mes_box_revision (
    revision_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    box_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_no INT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    reason VARCHAR(300) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    PRIMARY KEY (revision_id),
    UNIQUE KEY uk_box_revision (workorder_id, box_no, revision_no),
    UNIQUE KEY uk_box_request (workorder_id, operation_id),
    KEY idx_box_lookup (box_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_box_source (
    revision_id BIGINT NOT NULL,
    line_no INT NOT NULL,
    batch_id BIGINT NOT NULL,
    batch_label VARCHAR(160) NOT NULL,
    handoff_line_id BIGINT NULL,
    handoff_label VARCHAR(255) NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (revision_id, line_no),
    KEY idx_box_batch (batch_id),
    KEY idx_box_handoff (handoff_line_id),
    CONSTRAINT fk_box_revision FOREIGN KEY (revision_id) REFERENCES mes_box_revision (revision_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Quantities describe physical checks for this order only. No warehouse posting.
CREATE TABLE IF NOT EXISTS mes_order_kitting (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    bom_line_id BIGINT NULL,
    material VARCHAR(255) NOT NULL,
    material_code VARCHAR(64) NULL,
    unit_name VARCHAR(64) NOT NULL,
    required_qty DECIMAL(16,4) NOT NULL,
    confirmed_qty DECIMAL(16,4) NULL,
    actual_cost DECIMAL(14,2) NULL COMMENT '本项实际总额，人民币元',
    owner_name VARCHAR(64) NOT NULL,
    substitution_status VARCHAR(12) NOT NULL DEFAULT 'NONE',
    substitute VARCHAR(255) NULL,
    substitute_code VARCHAR(64) NULL,
    old_scope VARCHAR(255) NULL,
    new_scope VARCHAR(255) NULL,
    revision INT NOT NULL DEFAULT 1,
    UNIQUE KEY uq_kitting_bom (workorder_id,bom_line_id),
    FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_order_kitting_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    line_id BIGINT NOT NULL,
    revision INT NOT NULL,
    action_code VARCHAR(16) NOT NULL,
    evidence VARCHAR(500) NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL,
    request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    snapshot_json JSON NOT NULL,
    UNIQUE KEY uq_kitting_request (workorder_id,request_id),
    UNIQUE KEY uq_kitting_revision (line_id,revision),
    KEY ix_kitting_history (workorder_id,id),
    FOREIGN KEY (line_id) REFERENCES mes_order_kitting(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Supplemental records only. Existing orders, equipment and shipment state are unchanged.
CREATE TABLE IF NOT EXISTS mes_ops_resource (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 code VARCHAR(48) NOT NULL UNIQUE,
 name VARCHAR(100) NOT NULL,
 minutes_per_day INT NOT NULL,
 owner_name VARCHAR(60) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 CHECK (minutes_per_day BETWEEN 1 AND 1440)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_booking (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 resource_id BIGINT NOT NULL,
 work_day DATE NOT NULL,
 minutes_used INT NOT NULL,
 workorder_id BIGINT NULL,
 stage_id BIGINT NULL,
 attempt_no INT NULL,
 quantity INT NULL,
 note VARCHAR(255) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 void_reason VARCHAR(255) NULL,
 void_by BIGINT NULL,
 void_at DATETIME NULL,
 void_operation CHAR(36) NULL UNIQUE,
 KEY idx_ops_day(resource_id,work_day),
 KEY idx_ops_stage(workorder_id,stage_id,attempt_no),
 CHECK (minutes_used BETWEEN 1 AND 1440),
 CONSTRAINT fk_ops_resource FOREIGN KEY(resource_id) REFERENCES mes_ops_resource(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_cost (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 kind VARCHAR(20) NOT NULL,
 units DECIMAL(13,4) NOT NULL,
 unit_price DECIMAL(13,4) NOT NULL,
 note VARCHAR(255) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 void_reason VARCHAR(255) NULL,
 void_by BIGINT NULL,
 void_at DATETIME NULL,
 void_operation CHAR(36) NULL UNIQUE,
 KEY idx_ops_cost_order(workorder_id),
 CHECK (units>0 AND unit_price>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_version (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 workorder_id BIGINT NOT NULL,
 kind VARCHAR(12) NOT NULL,
 file_id BIGINT NOT NULL,
 sha256 CHAR(64) NOT NULL,
 batch_scope VARCHAR(100) NOT NULL,
 note VARCHAR(255) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 operation_id CHAR(36) NOT NULL UNIQUE,
 request_hash CHAR(64) NOT NULL,
 KEY idx_ops_version_order(workorder_id,kind,batch_scope,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- No historical dispatch is evidence of customer receipt.
CREATE TABLE IF NOT EXISTS mes_order_sales (
  workorder_id BIGINT PRIMARY KEY,
  sales_user_id BIGINT NOT NULL,
  assigned_by BIGINT NULL,
  assigned_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_sales_owner(sales_user_id,workorder_id),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_commerce_photo (
  photo_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  stage_id BIGINT NOT NULL,
  attempt_no INT NOT NULL,
  version BIGINT NOT NULL,
  purpose VARCHAR(16) NOT NULL,
  subject VARCHAR(128) NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  mime_type VARCHAR(32) NOT NULL,
  storage_key VARCHAR(120) NOT NULL UNIQUE,
  sha256 CHAR(64) NOT NULL,
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
  request_hash CHAR(64) NOT NULL,
  KEY idx_commerce_photo_stage(workorder_id,stage_id,attempt_no,purpose),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_shipping_proof (
  workorder_id BIGINT PRIMARY KEY,
  photo_id BIGINT NOT NULL UNIQUE,
  shipped_quantity INT NOT NULL,
  recipient VARCHAR(100) NOT NULL,
  address VARCHAR(500) NOT NULL,
  request_hash CHAR(64) NOT NULL,
  FOREIGN KEY(workorder_id) REFERENCES mes_shipping_dispatch(workorder_id),
  FOREIGN KEY(photo_id) REFERENCES mes_commerce_photo(photo_id),
  CHECK(shipped_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_customer_confirmation (
  workorder_id BIGINT PRIMARY KEY,
  confirmed_by BIGINT NOT NULL,
  confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  operation_id CHAR(36) NOT NULL,
  FOREIGN KEY(workorder_id) REFERENCES mes_shipping_dispatch(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_after_sales_case (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  feedback VARCHAR(1000) NOT NULL,
  photo_id BIGINT NOT NULL UNIQUE,
  batch_ref VARCHAR(80) NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  responsibility VARCHAR(80) NULL,
  decision VARCHAR(500) NULL,
  judged_by BIGINT NULL,
  judged_at DATETIME NULL,
  result VARCHAR(1000) NULL,
  resolved_by BIGINT NULL,
  resolved_at DATETIME NULL,
  KEY idx_after_sales_order(workorder_id,resolved_at),
  FOREIGN KEY(workorder_id) REFERENCES mes_shipping_dispatch(workorder_id),
  FOREIGN KEY(photo_id) REFERENCES mes_commerce_photo(photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 20261223_03_order_execution.sql
-- Existing flow rows keep their route snapshots. Only new explicitly planned orders receive a row.
CREATE TABLE IF NOT EXISTS mes_order_execution (
    workorder_id BIGINT PRIMARY KEY,
    phase VARCHAR(12) NOT NULL,
    sample_round INT NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    state VARCHAR(24) NOT NULL,
    spec_json JSON NOT NULL,
    issues_json JSON NOT NULL,
    source VARCHAR(16) NOT NULL,
    content_hash CHAR(64) NOT NULL,
    artwork_id BIGINT NULL,
    mould_user_id BIGINT NULL,
    mould_count INT NULL,
    sample_quantity INT NULL,
    confirmation VARCHAR(12) NULL,
    opened_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_execution_owner(opened_by,state),
    KEY idx_execution_mould(mould_user_id,state),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_execution_version (
    workorder_id BIGINT NOT NULL,
    revision INT NOT NULL,
    artwork_id BIGINT NULL,
    snapshot_json JSON NOT NULL,
    route_json JSON NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(workorder_id,revision),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_execution_change (
    change_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    revision INT NOT NULL,
    draft_json JSON NOT NULL,
    first_seq INT NOT NULL,
    requested_by BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL,
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at DATETIME NULL,
    decided_by BIGINT NULL,
    decision VARCHAR(500) NULL,
    KEY idx_execution_change(workorder_id,status),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_execution_receipt (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    actor BIGINT NOT NULL,
    action VARCHAR(24) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    result_version BIGINT NOT NULL,
    reason VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_execution_action(workorder_id,action),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_artwork_search (
    search_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    actor BIGINT NOT NULL,
    image_hash CHAR(64) NOT NULL,
    candidates_json JSON NOT NULL,
    new_order_id BIGINT NULL,
    source_order_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at DATETIME NULL,
    FOREIGN KEY(new_order_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(source_order_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 20261223_04_samples.sql
SET NAMES utf8mb4;

-- One comparison per mould set. Number zero records the reuse decision for this attempt.
CREATE TABLE IF NOT EXISTS mes_mould_report (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  stage_id BIGINT NOT NULL,
  attempt_no INT NOT NULL,
  revision INT NOT NULL,
  artwork_id BIGINT NOT NULL,
  set_no INT NOT NULL,
  action_name VARCHAR(16) NOT NULL,
  source_order_id BIGINT NULL,
  photo_id BIGINT NULL,
  checked_by BIGINT NOT NULL,
  checked_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  reason VARCHAR(500) NULL,
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  UNIQUE KEY uk_mould_set(stage_id,attempt_no,set_no),
  UNIQUE KEY uk_mould_photo(photo_id),
  KEY idx_mould_order(workorder_id,revision),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
  FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
  FOREIGN KEY(source_order_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(photo_id) REFERENCES badge_order_stage_photo(photo_id),
  CHECK ((set_no=0 AND action_name IN ('APPROVED','DECLINED') AND source_order_id IS NOT NULL AND photo_id IS NULL)
    OR (set_no>0 AND action_name='MADE' AND source_order_id IS NULL AND photo_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Decisions and releases remain attached to the exact route attempt, even after a reset.
CREATE TABLE IF NOT EXISTS mes_sample_checkpoint (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  workorder_id BIGINT NOT NULL,
  revision INT NOT NULL,
  sample_round INT NOT NULL,
  sample_quantity INT NOT NULL,
  confirmation VARCHAR(12) NOT NULL,
  artwork_id BIGINT NOT NULL,
  stage_id BIGINT NOT NULL,
  attempt_no INT NOT NULL,
  seq_no INT NOT NULL,
  final_stage TINYINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  feedback VARCHAR(1000) NULL,
  target_stage_id BIGINT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  decided_at DATETIME NULL,
  decided_by BIGINT NULL,
  released_at DATETIME NULL,
  released_by BIGINT NULL,
  UNIQUE KEY uk_sample_stage(stage_id,attempt_no),
  KEY idx_sample_order(workorder_id,revision,sample_round),
  FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
  FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
  FOREIGN KEY(target_stage_id) REFERENCES badge_order_stage(stage_id),
  FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
  CHECK (sample_round>0 AND sample_quantity>0 AND confirmation IN ('FINAL','STAGED')),
  CHECK (status IN ('PENDING','CONFIRMED','RELEASED','REJECTED','SUPERSEDED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_sample_evidence (
  photo_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  checkpoint_id BIGINT NOT NULL,
  source_type VARCHAR(32) CHARACTER SET ascii NOT NULL,
  inspection_id BIGINT NOT NULL,
  inspected_by BIGINT NOT NULL,
  qualified_quantity INT NOT NULL,
  storage_key VARCHAR(120) NOT NULL,
  sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
  UNIQUE KEY uk_sample_proof(source_type,inspection_id),
  KEY idx_sample_evidence(checkpoint_id),
  FOREIGN KEY(checkpoint_id) REFERENCES mes_sample_checkpoint(id),
  CHECK (qualified_quantity>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 20261223_05_sample_resume.sql
-- Preserve an unaffected bulk task when an approved downstream change requires new samples.
CREATE TABLE IF NOT EXISTS mes_sample_resume (
    workorder_id BIGINT PRIMARY KEY,
    first_seq INT NOT NULL,
    resume_stage_id BIGINT NULL,
    revision INT NOT NULL,
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(resume_stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 20261223_06_route_lots.sql
-- Each quantity belongs to exactly one live balance. Parents and all movements are retained.
CREATE TABLE IF NOT EXISTS mes_route_lot (
    lot_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    parent_id BIGINT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    phase VARCHAR(12) NOT NULL,
    sample_round INT NOT NULL,
    revision INT NOT NULL,
    round_no INT NOT NULL DEFAULT 1,
    state VARCHAR(20) NOT NULL,
    initial_qty INT NOT NULL,
    quantity INT NOT NULL,
    actor BIGINT NOT NULL,
    owner_id BIGINT NULL,
    supplier VARCHAR(100) NULL,
    check_id BIGINT NULL,
    paused_at DATETIME NULL,
    paused_by BIGINT NULL,
    paused_seconds BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_route_order(workorder_id,phase,stage_id,attempt_no,quantity),
    KEY idx_route_inbox(owner_id,state,quantity),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(parent_id) REFERENCES mes_route_lot(lot_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(check_id) REFERENCES mes_quality_check(id),
    CHECK (quantity BETWEEN 0 AND initial_qty AND initial_qty>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_merge (
    lot_id BIGINT NOT NULL,
    source_id BIGINT NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY(lot_id,source_id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id),
    FOREIGN KEY(source_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_packaging_route_lot (
    batch_id BIGINT PRIMARY KEY,
    lot_id BIGINT NOT NULL UNIQUE,
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_movement (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    operation_id CHAR(36) CHARACTER SET ascii UNIQUE NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    phase VARCHAR(12) NOT NULL,
    sample_round INT NOT NULL,
    lot_id BIGINT NULL,
    action VARCHAR(20) NOT NULL,
    actor BIGINT NOT NULL,
    quantity INT NOT NULL,
    request_json JSON NOT NULL,
    result_json JSON NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_move_order(workorder_id,phase,stage_id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_issue (
    issue_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    lot_id BIGINT NOT NULL,
    kind VARCHAR(24) NOT NULL,
    status VARCHAR(12) NOT NULL,
    quantity INT NOT NULL,
    reason VARCHAR(300) NOT NULL,
    actor BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decision VARCHAR(300) NULL,
    decided_by BIGINT NULL,
    decided_at DATETIME NULL,
    KEY idx_issue_order(workorder_id,status,lot_id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_route_photo (
    photo_id BIGINT PRIMARY KEY AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    lot_id BIGINT NOT NULL,
    revision INT NOT NULL,
    actor BIGINT NOT NULL,
    purpose VARCHAR(12) NOT NULL,
    storage_key VARCHAR(120) NOT NULL,
    mime_type VARCHAR(32) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii UNIQUE NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    used_by CHAR(36) CHARACTER SET ascii NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_route_photo(workorder_id,stage_id,attempt_no),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 20261223_07_workshop_alerts.sql
SET NAMES utf8mb4;

-- No default durations. The factory sets all three cumulative thresholds together.
CREATE TABLE IF NOT EXISTS mes_workshop_policy (
    code VARCHAR(64) PRIMARY KEY,
    version BIGINT NOT NULL,
    operator_minutes INT NOT NULL,
    department_minutes INT NOT NULL,
    chief_minutes INT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CHECK (operator_minutes>0 AND department_minutes>operator_minutes AND chief_minutes>department_minutes)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The adjusted due date is the Beijing wall-clock value entered by a supervisor.
CREATE TABLE IF NOT EXISTS mes_workshop_deadline (
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    due_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    PRIMARY KEY(stage_id,attempt_no),
    KEY idx_workshop_deadline_due(workorder_id,due_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Only a pause opened here may be resumed here. Other ON_HOLD states are independent.
CREATE TABLE IF NOT EXISTS mes_workshop_pause (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    started_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_by BIGINT NOT NULL,
    ended_at DATETIME NULL,
    ended_by BIGINT NULL,
    active_order BIGINT GENERATED ALWAYS AS (IF(ended_at IS NULL,workorder_id,NULL)) STORED,
    UNIQUE KEY uk_workshop_pause_open(active_order),
    KEY idx_workshop_pause_time(workorder_id,ended_at,started_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    CHECK (ended_at IS NULL OR ended_at>=started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_workshop_alert_operation (
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    actor BIGINT NOT NULL,
    workorder_id BIGINT NULL,
    stage_id BIGINT NULL,
    attempt_no INT NULL,
    code VARCHAR(64) NOT NULL,
    action VARCHAR(16) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    prior_json JSON NOT NULL,
    request_json JSON NOT NULL,
    reason VARCHAR(300) NOT NULL,
    result_version BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_workshop_action_order(workorder_id,created_at),
    KEY idx_workshop_action_code(code,created_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Append once per live source and recipient level. Assignment changes create a new source.
CREATE TABLE IF NOT EXISTS mes_workshop_notice (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    level_name VARCHAR(16) NOT NULL,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    lot_id BIGINT NULL,
    issue_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    kind VARCHAR(24) NOT NULL,
    owner_id BIGINT NULL,
    detail_json JSON NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    closed_at DATETIME NULL,
    UNIQUE KEY uk_workshop_notice_level(source_key,level_name),
    KEY idx_workshop_notice_active(closed_at,workorder_id),
    KEY idx_workshop_notice_order(workorder_id,created_at),
    KEY idx_workshop_notice_owner(owner_id,level_name,closed_at),
    FOREIGN KEY(workorder_id) REFERENCES mes_order_execution(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    CHECK (level_name IN ('OPERATOR','DEPARTMENT','CHIEF'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Organization templates never alter existing roles, assignments or production nodes.
CREATE TABLE IF NOT EXISTS mes_staff_department (
 code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 name VARCHAR(50) NOT NULL, enabled TINYINT(1) NOT NULL DEFAULT 1,
 sort_no INT NOT NULL DEFAULT 0, workshop_codes JSON NOT NULL, version BIGINT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_staff_template (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 department_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 name VARCHAR(50) NOT NULL, enabled TINYINT(1) NOT NULL DEFAULT 1,
 role_ids JSON NOT NULL, workshop_ids JSON NOT NULL, version BIGINT NOT NULL DEFAULT 1,
 UNIQUE KEY uk_staff_template_name(department_code,name),
 FOREIGN KEY(department_code) REFERENCES mes_staff_department(code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_staff_employee (
 user_id BIGINT PRIMARY KEY,
 department_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
 template_id BIGINT NULL, mode VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version BIGINT NOT NULL DEFAULT 1, updated_by VARCHAR(64) NOT NULL,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY idx_staff_department(department_code,template_id,user_id),
 FOREIGN KEY(department_code) REFERENCES mes_staff_department(code),
 FOREIGN KEY(template_id) REFERENCES mes_staff_template(id),
 CHECK (mode IN ('DEFAULT','CUSTOM','LEGACY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- 20261230_01_operations_insights.sql
-- 20261230_01_operations_insights.sql
-- Extra planning facts only. Keep all existing bookings and product dispositions.
CREATE TABLE IF NOT EXISTS mes_ops_person (
    resource_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE,
    FOREIGN KEY(resource_id) REFERENCES mes_ops_resource(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_booking_scope (
    booking_id BIGINT NOT NULL PRIMARY KEY,
    person_resource_id BIGINT NULL,
    revision INT NULL,
    phase VARCHAR(12) NULL,
    sample_round INT NULL,
    flow_version BIGINT NOT NULL,
    KEY idx_ops_person_booking(person_resource_id,booking_id),
    FOREIGN KEY(booking_id) REFERENCES mes_ops_booking(id),
    FOREIGN KEY(person_resource_id) REFERENCES mes_ops_person(resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The latest confirmed range covering a day wins. Zero explicitly closes a holiday.
CREATE TABLE IF NOT EXISTS mes_ops_calendar (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    resource_id BIGINT NOT NULL,
    first_day DATE NOT NULL,
    last_day DATE NOT NULL,
    minutes_available INT NOT NULL,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    request_hash CHAR(64) NOT NULL,
    KEY idx_ops_calendar(resource_id,last_day,first_day),
    FOREIGN KEY(resource_id) REFERENCES mes_ops_resource(id),
    CHECK (first_day<=last_day AND minutes_available BETWEEN 0 AND 1440)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- An append-only ETA never replaces an original return commitment.
CREATE TABLE IF NOT EXISTS mes_ops_return_plan (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    origin VARCHAR(12) NOT NULL,
    source_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    expected_at DATETIME NOT NULL,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    request_hash CHAR(64) NOT NULL,
    KEY idx_ops_eta(workorder_id,origin,source_id,attempt_no,id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Only unresolved discrepancies can be apportioned. Actual production facts stay immutable.
CREATE TABLE IF NOT EXISTS mes_ops_batch_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    origin VARCHAR(12) NOT NULL,
    source_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    supplier_qty BIGINT NOT NULL,
    transport_qty BIGINT NOT NULL,
    internal_qty BIGINT NOT NULL,
    unresolved_qty BIGINT NOT NULL,
    basis_hash CHAR(64) NULL,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    request_hash CHAR(64) NOT NULL,
    KEY idx_ops_review(workorder_id,origin,source_id,attempt_no,id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    CHECK (supplier_qty>=0 AND transport_qty>=0 AND internal_qty>=0 AND supplier_qty+transport_qty+internal_qty<=unresolved_qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- 20261230_02_quality_artwork.sql
-- Append-only rules and one verification per existing quality check. No default grants or new approvals.
CREATE TABLE IF NOT EXISTS mes_quality_art_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    stage_code VARCHAR(64) NOT NULL,
    phase VARCHAR(12) NOT NULL,
    revision BIGINT NOT NULL,
    artwork_id BIGINT NOT NULL,
    artwork_sha CHAR(64) CHARACTER SET ascii NOT NULL,
    design_no VARCHAR(128) NOT NULL,
    product_name VARCHAR(255) NOT NULL,
    craft VARCHAR(500) NOT NULL,
    context_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    items_json JSON NOT NULL,
    enabled TINYINT NOT NULL,
    actor BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_quality_art_operation(operation_id),
    KEY idx_quality_art_scope(workorder_id,stage_code,phase,id),
    KEY idx_quality_art_original(artwork_id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(stage_id) REFERENCES badge_order_stage(stage_id),
    FOREIGN KEY(artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
    CHECK (phase IN ('LEGACY','SAMPLE','BULK') AND revision>=0),
    CHECK ((enabled=1 AND JSON_LENGTH(items_json) BETWEEN 1 AND 20)
           OR (enabled=0 AND JSON_LENGTH(items_json)=0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_quality_art_result (
    check_id BIGINT NOT NULL PRIMARY KEY,
    rule_id BIGINT NOT NULL,
    lot_id BIGINT NULL,
    sample_round INT NOT NULL,
    scope_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    verdicts_json JSON NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(check_id) REFERENCES mes_quality_check(id),
    FOREIGN KEY(rule_id) REFERENCES mes_quality_art_rule(id),
    FOREIGN KEY(lot_id) REFERENCES mes_route_lot(lot_id),
    CHECK (sample_round>=0 AND JSON_LENGTH(verdicts_json) BETWEEN 1 AND 20)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- 20261230_03_mcp_read_grants.sql
-- Read-only MES tool grants. No seed tokens, no existing account or menu changes.
CREATE TABLE IF NOT EXISTS mes_mcp_grant (
 grant_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 owner_id BIGINT NOT NULL,
 auth_version BIGINT NOT NULL,
 issued_by BIGINT NOT NULL,
 issuer_version BIGINT NOT NULL,
 tools VARCHAR(240) NOT NULL,
 created_at DATETIME(3) NOT NULL,
 expires_at DATETIME(3) NOT NULL,
 revoked_at DATETIME(3) NULL,
 revoked_by BIGINT NULL,
 minute_slot BIGINT NOT NULL DEFAULT 0,
 calls INT NOT NULL DEFAULT 0,
 UNIQUE KEY uk_mcp_digest(token_digest),
 KEY idx_mcp_owner(owner_id,expires_at),
 CHECK (expires_at>created_at AND calls>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_mcp_order (
 grant_id BIGINT NOT NULL,
 workorder_id BIGINT NOT NULL,
 serial_no BIGINT NOT NULL,
 PRIMARY KEY (grant_id,workorder_id),
 UNIQUE KEY uk_mcp_serial(grant_id,serial_no),
 FOREIGN KEY (grant_id) REFERENCES mes_mcp_grant(grant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_mcp_audit (
 audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 grant_id BIGINT NULL,
 actor_id BIGINT NULL,
 operation VARCHAR(32) NOT NULL,
 outcome VARCHAR(32) NOT NULL,
 workorder_id BIGINT NULL,
 report_day DATE NULL,
 created_at DATETIME(3) NOT NULL,
 KEY idx_mcp_audit_grant(grant_id,audit_id),
 KEY idx_mcp_audit_time(created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- 20261230_04_order_intake_receipt.sql
-- Only fully verified workbooks are registered. A file may contain several imported sheets.
CREATE TABLE IF NOT EXISTS mes_order_intake_batch (
    batch_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor BIGINT NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_key VARCHAR(140) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    size_bytes BIGINT NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    sheet_name VARCHAR(31) COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_intake_file_sheet(actor,sha256,sheet_name),
    CHECK (size_bytes BETWEEN 1 AND 67108864)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- No business payloads or file paths in the receipt viewer. Review decisions use mes_execution_change.
CREATE TABLE IF NOT EXISTS mes_order_intake_receipt (
    receipt_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor BIGINT NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source VARCHAR(8) NOT NULL,
    batch_id BIGINT NULL,
    row_no INT NULL,
    workorder_id BIGINT NULL,
    serial_no BIGINT NULL,
    outcome VARCHAR(16) NOT NULL,
    issue VARCHAR(255) NULL,
    proposal_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    change_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_order_intake_operation(operation_id),
    KEY idx_order_intake_owner(actor,receipt_id),
    KEY idx_order_intake_batch(batch_id,row_no),
    KEY idx_order_intake_serial(serial_no,receipt_id),
    KEY idx_order_intake_review(workorder_id,outcome,proposal_hash),
    FOREIGN KEY(batch_id) REFERENCES mes_order_intake_batch(batch_id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    FOREIGN KEY(change_id) REFERENCES mes_execution_change(change_id),
    CHECK (source IN ('WEB','EXCEL') AND outcome IN ('CREATED','MATCHED','REVIEW','PARSE_ERROR')),
    CHECK ((batch_id IS NULL AND row_no IS NULL) OR (source='EXCEL' AND batch_id IS NOT NULL AND row_no BETWEEN 2 AND 20001))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 20261230_06_operations_cost.sql
-- One immutable receipt for each new budget, actual cost, correction or reversal.
-- Original actuals and their reversal fields continue to live in mes_ops_cost.
CREATE TABLE IF NOT EXISTS mes_ops_cost_operation (
    operation_id CHAR(36) NOT NULL PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    action_name VARCHAR(16) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    scope_version CHAR(64) NOT NULL,
    execution_revision INT NULL,
    phase VARCHAR(12) NULL,
    sample_round INT NULL,
    previous_cost_id BIGINT NULL UNIQUE,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    KEY idx_cost_operation_order(workorder_id,action_name),
    FOREIGN KEY(previous_cost_id) REFERENCES mes_ops_cost(id),
    CHECK (action_name IN ('costBudget','cost','voidCost')),
    CHECK ((action_name<>'voidCost' OR previous_cost_id IS NOT NULL)
       AND (action_name<>'costBudget' OR previous_cost_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A new version always represents the whole seven-item budget. NULL means unverified.
CREATE TABLE IF NOT EXISTS mes_ops_cost_budget (
    workorder_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    material_amount DECIMAL(18,2) NULL,
    labor_amount DECIMAL(18,2) NULL,
    machine_amount DECIMAL(18,2) NULL,
    outsource_amount DECIMAL(18,2) NULL,
    scrap_amount DECIMAL(18,2) NULL,
    rework_amount DECIMAL(18,2) NULL,
    other_amount DECIMAL(18,2) NULL,
    PRIMARY KEY(workorder_id,version),
    FOREIGN KEY(operation_id) REFERENCES mes_ops_cost_operation(operation_id),
    CHECK (version>0),
    CHECK (material_amount>=0 AND labor_amount>=0 AND machine_amount>=0
       AND outsource_amount>=0 AND scrap_amount>=0 AND rework_amount>=0 AND other_amount>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
