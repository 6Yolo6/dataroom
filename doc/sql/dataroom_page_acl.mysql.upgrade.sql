-- MySQL 8.0+ 页面授权增量升级，可重复执行。
-- 页面授权：仅新增表，不回填旧页面、不修改已有页面或用户数据。
-- USER 主体使用 dr_user.id，ROLE 主体使用 manager/developer/sharer。
-- 未显式授权的旧页面仅管理员可访问；授权不改变用户的粗角色。
CREATE TABLE IF NOT EXISTS dr_page_acl (
    id VARCHAR(50) NOT NULL,
    page_code VARCHAR(100) NOT NULL,
    subject_type VARCHAR(10) NOT NULL,
    subject_id VARCHAR(50) NOT NULL,
    can_view BOOLEAN NOT NULL DEFAULT FALSE,
    can_edit BOOLEAN NOT NULL DEFAULT FALSE,
    can_publish BOOLEAN NOT NULL DEFAULT FALSE,
    can_delete BOOLEAN NOT NULL DEFAULT FALSE,
    can_share BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (id),
    CONSTRAINT uk_page_acl_subject UNIQUE (page_code, subject_type, subject_id),
    CONSTRAINT ck_page_acl_subject_type CHECK (subject_type IN ('USER', 'ROLE')),
    INDEX idx_page_acl_subject (subject_type, subject_id, page_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='页面授权';
