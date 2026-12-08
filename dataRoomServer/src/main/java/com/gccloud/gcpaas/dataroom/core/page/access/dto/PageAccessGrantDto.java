package com.gccloud.gcpaas.dataroom.core.page.access.dto;

import lombok.Data;

import java.util.List;

@Data
public class PageAccessGrantDto {
    private String subjectType;
    private String subjectId;
    private List<String> permissions;
}
