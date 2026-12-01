-- =====================================================================
-- 部署说明（本文件 = 唯一建库脚本）
-- ---------------------------------------------------------------------
-- 【全新部署】只执行本文件即可，不必手工执行 db/migration/V2~V10：
--   mysql -u root -p --default-character-set=utf8mb4 < database-init.sql
--   文件首部的 SET NAMES utf8mb4 保证客户端未指定字符集时中文也不乱码。
--
-- 【本文件即 Flyway V2~V10 全部迁移后的终态】，逐项对应：
--   V2 nlp_task.mode / nlp_task.failed_ids / qc_task.failed_ids
--   V3 user_llm_config.interpret_enabled / review_enabled / term_suggest_enabled
--      （同批加入的 chat_enabled 已被 V6 删除，本文件不含该列，不是遗漏）
--   V4 idx_records_vt_desc_id 取代 idx_records_visit_time
--   V5 idx_records_org_ct_id        V6 删除 user_llm_config.chat_enabled
--   V7 idx_records_org_status_vt / idx_records_status_vt
--   V8 idx_records_org_agg          V9 clean_task 表
--   V10 dict_archive_version.archived_count（区分「空词典快照」与「快照已被清理」）
--
-- 【结构来源】建表语句整段取自 2026-12-01 开发库 tcm_ehr 的 SHOW CREATE TABLE，
--   不是手抄；同批核对过 18 张表的列名、类型、默认值、索引与列注释。
--   2026-12-01 实测（MySQL 9.7.2）：单独执行本文件 与「本文件 + V2~V10」的结构快照 0 差异。
--
-- 【应用启动】spring.flyway baseline-version=1，以本文件建的库为基线接管；
--   V2~V10 都是 information_schema 守卫的幂等脚本，新库上空操作，不会重复改表。
--
-- 【旧库升级】CREATE TABLE IF NOT EXISTS 不变更已存在的表结构，
--   请勿用本文件升级旧库 —— 由应用启动时的 Flyway 自动完成。
--   本文件可重复执行（建表幂等 + INSERT IGNORE）。
-- =====================================================================
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS tcm_ehr
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE tcm_ehr;

CREATE TABLE IF NOT EXISTS users (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  username varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  password varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  role varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '角色：管理员/用户',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  status varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'active' COMMENT 'active/disabled',
  PRIMARY KEY (id),
  UNIQUE KEY username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户表';

CREATE TABLE IF NOT EXISTS organizations (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  code varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '组织唯一编码，如 NEURO-2026；创建时即校验，防抢占',
  name varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '组织显示名，可重复',
  purpose varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '用途说明（可选）',
  status varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'active' COMMENT 'active/stopped/archived',
  owner_user_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '所有者冗余列（权威=organization_members.role=owner）；createOrg/reassignOwner/transferOwner 三处写路径同事务同步',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY code (code),
  KEY idx_org_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='组织';

CREATE TABLE IF NOT EXISTS organization_members (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  org_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  user_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  role varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'owner=所有者 / member=成员',
  is_primary tinyint NOT NULL DEFAULT '1' COMMENT '主组织标记，预留一人多组织',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_org_user (org_id,user_id),
  KEY idx_member_user (user_id,is_primary) COMMENT '每请求按 user_id 取主组织，必须有',
  CONSTRAINT fk_member_org FOREIGN KEY (org_id) REFERENCES organizations (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='组织成员';

CREATE TABLE IF NOT EXISTS records (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '主键UUID',
  registration_no varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '登记号',
  outpatient_no varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '门诊号',
  gender varchar(10) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '性别',
  age varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '年龄',
  visit_count int DEFAULT NULL COMMENT '就诊次数',
  western_diagnosis text COLLATE utf8mb4_unicode_ci COMMENT '西医诊断',
  tcm_diagnosis text COLLATE utf8mb4_unicode_ci COMMENT '中医诊断',
  present_illness text COLLATE utf8mb4_unicode_ci COMMENT '现病史',
  chief_complaint text COLLATE utf8mb4_unicode_ci COMMENT '主诉',
  self_report text COLLATE utf8mb4_unicode_ci COMMENT '自诉',
  inspection text COLLATE utf8mb4_unicode_ci COMMENT '望诊',
  pulse text COLLATE utf8mb4_unicode_ci COMMENT '脉诊',
  tongue text COLLATE utf8mb4_unicode_ci COMMENT '舌诊',
  physical_exam text COLLATE utf8mb4_unicode_ci COMMENT '查体',
  pattern text COLLATE utf8mb4_unicode_ci COMMENT '辨证结论/证候',
  prescription text COLLATE utf8mb4_unicode_ci COMMENT '草药',
  follow_up text COLLATE utf8mb4_unicode_ci COMMENT '随访',
  treatment_effect text COLLATE utf8mb4_unicode_ci COMMENT '治疗效果',
  department varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '开单科室',
  doctor_id varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '医生工号',
  visit_time datetime DEFAULT NULL COMMENT '接诊时间',
  structured_data json DEFAULT NULL COMMENT '结构化数据（NLP抽取结果）',
  qc_results json DEFAULT NULL COMMENT '质控检查结果',
  score int DEFAULT NULL COMMENT '质控评分（满分100）',
  grade varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '分级：合格/待复核/无效（**只做质控结论**，不再当权限用）',
  org_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT '' COMMENT '归属组织；空=无组织，代码层降级为“无数据”（fail-closed）',
  status varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '状态：pending/reviewing/completed/invalid',
  governed tinyint NOT NULL DEFAULT '0' COMMENT '已清洗标记（清洗+术语归一完成后置1）',
  manually_edited tinyint GENERATED ALWAYS AS ((case when (not(json_valid(structured_data))) then 0 when (lower(json_unquote(json_extract(structured_data,_utf8mb4'$._meta.manuallyEdited'))) = _utf8mb4'true') then 1 when ((json_type(json_extract(structured_data,_utf8mb4'$._meta.manuallyEdited')) in (_utf8mb4'INTEGER',_utf8mb4'DOUBLE',_utf8mb4'DECIMAL')) and (truncate(cast(json_extract(structured_data,_utf8mb4'$._meta.manuallyEdited') as decimal(65,30)),0) <> 0)) then 1 else 0 end)) STORED NOT NULL COMMENT '是否人工修改过结构化数据（由 structured_data._meta.manuallyEdited 派生，应用侧只读）',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  update_time datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  text_hash char(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '21 字段 MD5；NULL = 不参与唯一约束',
  PRIMARY KEY (id),
  UNIQUE KEY uk_records_org_text_hash (org_id,text_hash),
  KEY idx_records_org_vt_id (org_id,visit_time DESC,id),
  KEY idx_records_org_dept_vt (org_id,department,visit_time DESC,id),
  KEY idx_records_org_grade_gov (org_id,grade,governed),
  KEY idx_records_org_score_desc_id (org_id,score DESC,id),
  KEY idx_records_org_regno_id (org_id,registration_no,id),
  KEY idx_records_vt_desc_id (visit_time DESC,id),
  KEY idx_records_org_ct_id (org_id,create_time DESC,id),
  KEY idx_records_org_status_vt (org_id,status,visit_time DESC,id),
  KEY idx_records_status_vt (status,visit_time DESC,id),
  KEY idx_records_org_agg (org_id,visit_time,department,grade)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='病历表';

CREATE TABLE IF NOT EXISTS review_tasks (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  record_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  status varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '状态：pending/completed/obsolete',
  issue_type varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '问题类型（缺失字段/逻辑冲突/评分不达标）',
  score int DEFAULT NULL COMMENT '当前评分',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  deadline_time datetime DEFAULT NULL COMMENT '复核截止时间（创建时间+7个自然日 —— 原写「工作日」有误，2026-10-05 校正；实现按自然日算）',
  reviewed_by varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '复核人用户名',
  completed_time datetime DEFAULT NULL COMMENT '复核完成时间',
  is_obsolete tinyint NOT NULL DEFAULT '0' COMMENT '作废标记：病历重新评分后不再是待复核则置1（查询/统计/看板统一过滤 is_obsolete=0）',
  org_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '任务所属组织；写入时打标，避免查询期 JOIN（QueryWrapper 不便 JOIN，而 listTasks 是高频路径）',
  active_key varchar(36) COLLATE utf8mb4_unicode_ci GENERATED ALWAYS AS (if((is_obsolete = 0),record_id,NULL)) STORED COMMENT '活跃行=record_id，作废行=NULL；配合 uk_record_active 约束「一个病历至多一条待复核任务」',
  PRIMARY KEY (id),
  UNIQUE KEY uk_record_active (active_key),
  KEY idx_record_id (record_id),
  KEY idx_obsolete (is_obsolete),
  KEY idx_review_org_obsolete_created (org_id,is_obsolete,create_time),
  KEY idx_review_org_obsolete_status_deadline (org_id,is_obsolete,status,deadline_time),
  CONSTRAINT fk_review_record FOREIGN KEY (record_id) REFERENCES records (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='复核任务表';

CREATE TABLE IF NOT EXISTS operation_log (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '主键UUID',
  log_time datetime NOT NULL COMMENT '操作时间',
  operator varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '操作人用户名',
  role varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '操作人角色：管理员/用户',
  action varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '操作类型：数据清洗/数据集导出/词典导入/词典回滚/人工复核/批量重算',
  object_type varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '对象类型（record/dictionary/…）；无单一对象的批量操作留 NULL',
  object_id varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '对象 ID（如病历 ID）；与 object_type 成对使用',
  target varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '操作对象：筛选范围/文件名/词典类型/病历ID',
  detail text COLLATE utf8mb4_unicode_ci COMMENT '操作明细',
  org_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '操作时所属组织，留痕用（按它做三档可见性）',
  PRIMARY KEY (id),
  KEY idx_log_time (log_time),
  KEY idx_action (action),
  KEY idx_log_object (org_id,object_type,object_id,log_time),
  KEY idx_group_time (org_id,log_time),
  KEY idx_operator_time (operator,log_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='操作日志表';

CREATE TABLE IF NOT EXISTS nlp_task (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '任务ID(UUID)',
  status varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '状态：QUEUED/RUNNING/COMPLETED/CANCELLED/INTERRUPTED/FAILED',
  total int NOT NULL DEFAULT '0' COMMENT '计划处理条数',
  done int NOT NULL DEFAULT '0' COMMENT '已处理条数',
  success int NOT NULL DEFAULT '0' COMMENT '成功条数',
  failed int NOT NULL DEFAULT '0' COMMENT '失败条数',
  current_label varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '当前处理的病历标识',
  filters_json text COLLATE utf8mb4_unicode_ci COMMENT '筛选范围(JSON)',
  request_key varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '幂等键（批次5；同组织内唯一，NULL 不参与唯一性）',
  created_by varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交人用户名',
  failure_list json DEFAULT NULL COMMENT '失败清单(仅存前500条)',
  failure_truncated tinyint NOT NULL DEFAULT '0' COMMENT '失败清单是否被截断',
  org_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交时所属组织（组织隔离查询用）',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  started_at datetime DEFAULT NULL COMMENT '开始时间',
  finished_at datetime DEFAULT NULL COMMENT '结束时间',
  cancel_requested tinyint NOT NULL DEFAULT '0' COMMENT '1=已请求取消',
  mode varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'EXTRACT / NORMALIZE_ONLY',
  failed_ids json DEFAULT NULL COMMENT '完整失败记录ID集合（仅重试失败用）',
  PRIMARY KEY (id),
  UNIQUE KEY uk_nlp_task_req (org_id,request_key),
  KEY idx_status (status),
  KEY idx_create_time (create_time),
  KEY idx_nlp_task_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='NLP批量解析任务表';

-- 批次 16 #3：NLP 批任务的明细（ID 集合落库，支持重启后从断点续跑）
-- 与 nlp_task 同库；一行一条病历，含 seq 游标与处理状态。
CREATE TABLE IF NOT EXISTS nlp_task_items (
  id bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  task_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '所属任务（nlp_task.id，宽度与父表一致）',
  record_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '待处理病历（records.id，宽度与父表一致）',
  seq int NOT NULL COMMENT '提交顺序（0 起），进度游标按它推进',
  status varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / DONE / FAILED',
  reason varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '失败原因（仅在 FAILED 时写）',
  create_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入队时间',
  update_time datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '状态变更时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_task_record (task_id,record_id),
  KEY idx_task_status_seq (task_id,status,seq),
  KEY idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='批量解析任务的记录 ID 集合与逐条状态（批次 16 工作项 3）';


CREATE TABLE IF NOT EXISTS qc_task (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '任务ID(UUID)',
  status varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '状态：QUEUED/RUNNING/COMPLETED/CANCELLED/INTERRUPTED/FAILED',
  total int NOT NULL DEFAULT '0' COMMENT '计划处理条数',
  done int NOT NULL DEFAULT '0' COMMENT '已处理条数',
  success int NOT NULL DEFAULT '0' COMMENT '成功条数',
  failed int NOT NULL DEFAULT '0' COMMENT '失败条数',
  qualified int NOT NULL DEFAULT '0' COMMENT '合格数',
  pending_review int NOT NULL DEFAULT '0' COMMENT '待复核数',
  invalid int NOT NULL DEFAULT '0' COMMENT '无效数',
  current_label varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '当前处理的病历标识',
  filters_json text COLLATE utf8mb4_unicode_ci COMMENT '筛选范围(JSON)',
  request_key varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '幂等键（批次5；同组织内唯一，NULL 不参与唯一性）',
  created_by varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交人用户名',
  role varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交时角色快照，仅用于审计日志回填',
  org_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交时所属组织快照，供 worker 重建 RecordFilter（数据域）',
  failure_list json DEFAULT NULL COMMENT '失败清单(仅存前500条)',
  failure_truncated tinyint NOT NULL DEFAULT '0' COMMENT '失败清单是否被截断',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  started_at datetime DEFAULT NULL COMMENT '开始时间',
  finished_at datetime DEFAULT NULL COMMENT '结束时间',
  cancel_requested tinyint NOT NULL DEFAULT '0' COMMENT '1=已请求取消',
  failed_ids json DEFAULT NULL COMMENT '完整失败记录ID集合（仅重试失败用）',
  PRIMARY KEY (id),
  UNIQUE KEY uk_qc_task_req (org_id,request_key),
  KEY idx_status (status),
  KEY idx_create_time (create_time),
  KEY idx_qc_task_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='质控批量重算任务表';

-- 数据清洗任务表（2026-10-20）：清洗由「同步接口」改「异步任务」，支持进度查询与取消。
-- 结构与 qc_task / nlp_task 同构（复用 AbstractBatchTask 的状态机与进度字段）。
CREATE TABLE IF NOT EXISTS clean_task (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '任务ID(UUID)',
  status varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '状态：QUEUED/RUNNING/COMPLETED/CANCELLED/INTERRUPTED/FAILED',
  total int NOT NULL DEFAULT '0' COMMENT '计划处理条数',
  done int NOT NULL DEFAULT '0' COMMENT '已处理条数',
  success int NOT NULL DEFAULT '0' COMMENT '成功条数',
  failed int NOT NULL DEFAULT '0' COMMENT '失败条数',
  current_label varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '当前处理的病历标识',
  filters_json text COLLATE utf8mb4_unicode_ci COMMENT '筛选范围(JSON)',
  request_key varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '幂等键',
  created_by varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交人用户名',
  org_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提交时所属组织快照，供 worker 重建 RecordFilter（数据域）',
  failure_list json DEFAULT NULL COMMENT '失败清单(仅存前500条)',
  failed_ids json DEFAULT NULL COMMENT '完整失败记录ID集合',
  failure_truncated tinyint NOT NULL DEFAULT '0' COMMENT '失败清单是否被截断',
  skip_normalize tinyint NOT NULL DEFAULT '0' COMMENT '1=跳过术语归一；0=执行归一（默认）',
  deduped int NOT NULL DEFAULT '0' COMMENT '去重标记数',
  repaired int NOT NULL DEFAULT '0' COMMENT '字段清理数',
  isolated int NOT NULL DEFAULT '0' COMMENT '脏数据隔离数',
  normalized int NOT NULL DEFAULT '0' COMMENT '术语归一实体数',
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  started_at datetime DEFAULT NULL COMMENT '开始时间',
  finished_at datetime DEFAULT NULL COMMENT '结束时间',
  cancel_requested tinyint NOT NULL DEFAULT '0' COMMENT '1=已请求取消',
  PRIMARY KEY (id),
  UNIQUE KEY uk_clean_task_req (org_id,request_key),
  KEY idx_clean_status (status),
  KEY idx_clean_create_time (create_time),
  KEY idx_clean_org (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据清洗任务表';

CREATE TABLE IF NOT EXISTS dictionary_terms (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  org_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT '''''=系统基础层（不用 NULL，见注 1）',
  type varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'disease/pattern/symptom/herb/formula/tongue/pulse/treatment（见 EntityTypes.dictKeys，共 8 类）',
  standard_term varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL,
  aliases json DEFAULT NULL,
  create_time datetime DEFAULT CURRENT_TIMESTAMP,
  update_time datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_org_type_term (org_id,type,standard_term)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='术语词典词条';

CREATE TABLE IF NOT EXISTS dict_proposal (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  org_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT '''''=系统基础层',
  type varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  submit_user_id varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '提交人用户名（登录 username，非 user.id）',
  status varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'pending/approved/rejected',
  audit_user_id varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '审核人（组长）用户名',
  audit_comment varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  create_time datetime NOT NULL,
  audit_time datetime DEFAULT NULL,
  purge_after datetime DEFAULT NULL COMMENT '仅 rejected：+7天后惰性清理快照；主记录永久保留',
  PRIMARY KEY (id),
  KEY idx_pending (org_id,type,status),
  KEY idx_purge (status,purge_after)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='词典基线更新提案';

CREATE TABLE IF NOT EXISTS dict_proposal_term (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  proposal_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  standard_term varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL,
  aliases json DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_proposal (proposal_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='提案术语快照（提交时的完整目标基线）';

CREATE TABLE IF NOT EXISTS dict_archive_version (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  org_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT '''''=系统基础层，与组织层独立计数',
  type varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  version_no int NOT NULL COMMENT '组内递增版本号',
  proposal_id varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '来源提案；管理员直写导入时为 NULL',
  merge_time datetime NOT NULL,
  merge_user_id varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '合并人用户名（登录 username，非 user.id）',
  comment varchar(300) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  archived_count int DEFAULT NULL COMMENT '归档时的词条数；区分「空词典快照」与「快照已被清理」',
  PRIMARY KEY (id),
  UNIQUE KEY uk_org_type_no (org_id,type,version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='基线归档版本元信息（永久保留）';

CREATE TABLE IF NOT EXISTS dict_archive_term (
  id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  version_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  standard_term varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL,
  aliases json DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_version (version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='基线归档术语快照（每组每 type 仅留最近 5 份）';

CREATE TABLE IF NOT EXISTS dictionary_versions (
  org_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT '''''=系统基础层',
  type varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'disease/pattern/symptom/herb/formula/tongue/pulse/treatment（见 EntityTypes.dictKeys，共 8 类）',
  version varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'DB 侧内容版本：该 (org,type) 词条内容的 SHA-256 前 32 位十六进制',
  indexed_version varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'ES 侧已灌入的版本；NULL 或 <> version 即「待重建」',
  indexed_at datetime DEFAULT NULL COMMENT '最近一次成功灌入 ES 的时间',
  update_time datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (org_id,type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='词典内容版本与 ES 索引状态（按组织）';

CREATE TABLE IF NOT EXISTS qc_rules (
  org_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  rules_json longtext COLLATE utf8mb4_unicode_ci NOT NULL,
  update_time datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (org_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='质控规则（每组织一份）';

CREATE TABLE IF NOT EXISTS user_llm_config (
  user_id varchar(36) COLLATE utf8mb4_unicode_ci NOT NULL,
  enabled tinyint NOT NULL DEFAULT '0',
  provider varchar(30) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  base_url varchar(300) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  model varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  temperature double DEFAULT NULL,
  timeout int DEFAULT NULL,
  api_key varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'AES-256-GCM 加密后的密文（Base64）',
  update_time datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  interpret_enabled tinyint NOT NULL DEFAULT '1' COMMENT 'AI 解读是否单独用 LLM',
  review_enabled tinyint NOT NULL DEFAULT '1' COMMENT '复核意见是否单独用 LLM',
  term_suggest_enabled tinyint NOT NULL DEFAULT '1' COMMENT '术语建议是否单独用 LLM',
  PRIMARY KEY (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户 LLM 配置';

-- =====================================================================
-- 参考 / 演示数据
-- ---------------------------------------------------------------------
-- 只填「非病历、且非程序自动生成」的表。确定性主键 + INSERT IGNORE，可重复执行。
-- 全部用户密码均为 123456（BCrypt 哈希见下）。
--
-- 本文件【不含】：
--   病历相关      records / review_tasks / nlp_task / nlp_task_items / qc_task / operation_log
--                 （自行导入，不入本文件）
--   术语词典      dictionary_terms / dictionary_versions
--                 —— 程序启动时自动从 data/dictionaries/*.json 播种基础层并重建 ES
--                 （见 DataInitializationListener.seedBaseIfEmpty / reconcileLayer）
--   质控规则      qc_rules —— 无行时回退 QcRuleSet.defaults()，无需播种
--   用户私密配置  user_llm_config —— 每用户在「导入 LLM」里自行保存
--   词典提案/归档 dict_proposal / dict_proposal_term / dict_archive_version / dict_archive_term
--                 —— 由业务（提案/审核/归档）流程产生
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. 用户
-- ---------------------------------------------------------------------
INSERT IGNORE INTO users (id, username, password, role, status) VALUES
('admin-0001',     'admin',    '$2a$10$N.zmdr9k7uOCQb376NoUnuTJ8iAt6Z5EHsM8lE9lBOsl7iKTVKIUi', '管理员', 'active'),
('audit-0001',     'auditor',  '$2a$10$N.zmdr9k7uOCQb376NoUnuTJ8iAt6Z5EHsM8lE9lBOsl7iKTVKIUi', '用户',   'active'),
('user-demo-0001', 'zhangsan', '$2a$10$N.zmdr9k7uOCQb376NoUnuTJ8iAt6Z5EHsM8lE9lBOsl7iKTVKIUi', '用户',   'active'),
('user-demo-0002', 'lisi',     '$2a$10$N.zmdr9k7uOCQb376NoUnuTJ8iAt6Z5EHsM8lE9lBOsl7iKTVKIUi', '用户',   'active');

-- ---------------------------------------------------------------------
-- 2. 组织（无自动播种，需填充）
--    owner_user_id 是冗余列，权威 = 下面成员行的 role='owner'，两者必须一致。
-- ---------------------------------------------------------------------
INSERT IGNORE INTO organizations (id, code, name, purpose, status, owner_user_id) VALUES
('grp-default-2026', 'DEFAULT', '默认组织', '演示与测试用组织', 'active', 'admin-0001');

-- ---------------------------------------------------------------------
-- 3. 组织成员
--    admin 为组长（owner）；其余为普通成员。每个用户只有这一个成员身份
--    → is_primary=1（即「当前组织」）；多组织时由程序维护「每用户至多一个 is_primary=1」。
--
--    一个组织只允许一个 owner：transferOwner 取 owners.get(0) 降级、leave 自动提拔继任者、
--    removeMember 拒绝移除 owner，且 organizations.owner_user_id 必须同事务跟随。
--    ⇒ 组长只能有一个，这里给 admin。
--
--    权限按角色走：owner 全权；member 的写权限由「分层写入 / 本组组长」规则判定，
--    成员行上不再单独存 can_write_dictionary / can_write_qc_rules 开关
--    （2026-11 权限矩阵改版已删除这两列，本文件同步不含）。
--
--    ⚠️ admin 必须有成员行，不能只靠 users.role='管理员'。
--    「管理员看全部」只在**请求线程**生效（RequestUtils.viewAllOrgs）；后台 worker
--    （NLP 批解析 / 质控批量重算）没有请求上下文，只能按任务快照的 org_id 重建数据域。
--    若 admin 无组织，则提交侧按「看全部」数出 total=N，worker 侧按空组织 fail-closed
--    命中 0 条 → 任务落成 INTERRUPTED。
--    列表 / 详情 / 取消三处判权口径已统一（RequestUtils.sameOrgScope）：列表按
--    org_id 等值查询，详情与取消按「同一个组织域」判 —— 两边都空（无组织用户 × 无组织任务）
--    算同一个域、放行；真正的组织仍要求严格相等。故无组织用户能看见并取消自己的任务，
--    不会再出现「列表里在、详情说不在」。
-- ---------------------------------------------------------------------
INSERT IGNORE INTO organization_members
  (id, org_id, user_id, role, is_primary) VALUES
('mem-default-admin',   'grp-default-2026', 'admin-0001',     'owner',  1),
('mem-default-auditor', 'grp-default-2026', 'audit-0001',     'member', 1),
('mem-default-zhang',   'grp-default-2026', 'user-demo-0001', 'member', 1),
('mem-default-li',      'grp-default-2026', 'user-demo-0002', 'member', 1);
