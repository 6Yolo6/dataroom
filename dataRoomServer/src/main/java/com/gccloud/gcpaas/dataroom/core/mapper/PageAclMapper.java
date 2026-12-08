package com.gccloud.gcpaas.dataroom.core.mapper;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gccloud.gcpaas.dataroom.core.entity.PageAclEntity;

import java.util.List;

public interface PageAclMapper extends DataRoomMapper<PageAclEntity> {

    default List<PageAclEntity> getByPageCode(String pageCode) {
        return selectList(new QueryWrapper<PageAclEntity>()
                .eq("page_code", pageCode)
                .orderByAsc("subject_type", "subject_id"));
    }

    default int deleteByPageCode(String pageCode) {
        return delete(new QueryWrapper<PageAclEntity>().eq("page_code", pageCode));
    }

    default int deleteForSubject(String pageCode, String subjectType, String subjectId) {
        return delete(new QueryWrapper<PageAclEntity>()
                .eq("page_code", pageCode)
                .eq("subject_type", subjectType)
                .eq("subject_id", subjectId));
    }
}
