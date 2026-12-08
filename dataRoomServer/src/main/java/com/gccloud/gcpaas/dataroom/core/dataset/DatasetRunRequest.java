package com.gccloud.gcpaas.dataroom.core.dataset;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.HashMap;
import java.util.Map;

/**
 * 数据集执行请求
 */
@Data
public class DatasetRunRequest {
    @Schema(description = "访问者取数的已发布页面编码；开发者直接执行时可省略", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String pageCode;

    @Schema(description = "访问者必须为published", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private com.gccloud.gcpaas.dataroom.core.constant.PageStatus pageStatus;

    /**
     * 数据集编码
     */
    @Schema(description = "数据集编码", requiredMode = Schema.RequiredMode.REQUIRED)
    private String datasetCode;
    /**
     * 图表名称
     */
    @Schema(description = "图表名称",requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String chartName;
    /**
     * 入参列表
     */
    @JsonAlias("paramMap")
    @Schema(description = "数据集参数",requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Map<String, Object> inputParam = new HashMap<>();
}
