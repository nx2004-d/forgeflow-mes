-- FORGEFLOW MES mini program account and production department authorization.
-- Safe to run repeatedly on MySQL 8.

create table if not exists badge_user_department (
    user_id bigint not null comment 'MES user ID',
    workshop_id bigint not null comment 'Production department ID',
    primary_flag char(1) not null default 'N' comment 'Primary department: Y/N',
    create_by varchar(64) default '' comment 'Created by',
    create_time datetime comment 'Created at',
    primary key (user_id, workshop_id),
    key idx_badge_user_department_workshop (workshop_id)
) engine=InnoDB default charset=utf8mb4 comment='Mini program user production department authorization';

create table if not exists badge_mini_binding (
    binding_id bigint not null auto_increment comment 'Binding ID',
    user_id bigint not null comment 'MES user ID',
    open_id varchar(64) not null comment 'WeChat mini program openid',
    union_id varchar(64) default null comment 'WeChat unionid',
    status char(1) not null default '0' comment '0 active, 1 disabled',
    bind_time datetime not null comment 'Bound at',
    last_login_time datetime default null comment 'Last mini program login',
    create_by varchar(64) default '' comment 'Created by',
    create_time datetime comment 'Created at',
    update_by varchar(64) default '' comment 'Updated by',
    update_time datetime comment 'Updated at',
    primary key (binding_id),
    unique key uk_badge_mini_binding_user (user_id),
    unique key uk_badge_mini_binding_openid (open_id)
) engine=InnoDB default charset=utf8mb4 comment='WeChat mini program user binding';

create table if not exists badge_mini_bind_code (
    code_id bigint not null auto_increment comment 'Binding code ID',
    user_id bigint not null comment 'MES user ID',
    code_hash char(64) not null comment 'SHA-256 hash of one-time code',
    status char(1) not null default '0' comment '0 unused, 1 used, 2 invalid',
    expire_time datetime not null comment 'Expires at',
    used_time datetime default null comment 'Used at',
    create_by varchar(64) default '' comment 'Created by',
    create_time datetime comment 'Created at',
    primary key (code_id),
    unique key uk_badge_mini_bind_code_hash (code_hash),
    key idx_badge_mini_bind_code_user (user_id, status, expire_time)
) engine=InnoDB default charset=utf8mb4 comment='One-time mini program binding codes';

