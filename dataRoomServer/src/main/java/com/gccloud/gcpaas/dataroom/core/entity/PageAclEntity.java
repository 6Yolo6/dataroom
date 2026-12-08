package com.gccloud.gcpaas.dataroom.core.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * One page grant for an immutable user ID or a built-in role.
 * Grants use physical deletion so a full replacement cannot retain stale permissions.
 */
@Data
@TableName("dr_page_acl")
public class PageAclEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private String id;

    private String pageCode;
    private String subjectType;
    private String subjectId;
    private Boolean canView = false;
    private Boolean canEdit = false;
    private Boolean canPublish = false;
    private Boolean canDelete = false;
    private Boolean canShare = false;
}
