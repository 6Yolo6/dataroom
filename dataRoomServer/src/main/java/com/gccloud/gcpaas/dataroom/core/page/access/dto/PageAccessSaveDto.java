package com.gccloud.gcpaas.dataroom.core.page.access.dto;

import lombok.Data;

import java.util.List;

@Data
public class PageAccessSaveDto {
    private String pageCode;
    private List<PageAccessGrantDto> grants;
}
