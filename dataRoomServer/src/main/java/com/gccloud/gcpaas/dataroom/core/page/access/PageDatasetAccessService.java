package com.gccloud.gcpaas.dataroom.core.page.access;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.gccloud.gcpaas.dataroom.core.constant.PageStatus;
import com.gccloud.gcpaas.dataroom.core.dataset.DatasetRunRequest;
import com.gccloud.gcpaas.dataroom.core.entity.PageStageEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.page.service.PageStageService;
import jakarta.annotation.Resource;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import java.util.Collection;
import java.util.Map;

/** Authorizes published-page queries without granting direct dataset development access. */
@Service
public class PageDatasetAccessService {
    @Resource
    private PageAccessService pageAccessService;
    @Resource
    private PageStageService pageStageService;

    public void requireRun(DatasetRunRequest request) {
        if (request == null || StringUtils.isBlank(request.getDatasetCode())) {
            throw new DataRoomException("数据集编码不能为空");
        }
        // Developers retain their existing system-wide dataset development capability.
        // Page ACLs constrain page resources; they do not implement dataset or row ACLs.
        if (pageAccessService.isDeveloper()) return;
        if (StringUtils.isBlank(request.getPageCode()) || request.getPageStatus() != PageStatus.PUBLISHED) {
            throw new DataRoomException("请从获授权的已发布看板访问数据", 403);
        }
        pageAccessService.requireRead(request.getPageCode(), PageStatus.PUBLISHED);
        PageStageEntity published = pageStageService.getByCode(request.getPageCode(), PageStatus.PUBLISHED);
        if (published == null || published.getPageConfig() == null
                || !containsDataset(published.getPageConfig().getChartList(), request.getDatasetCode())) {
            throw new DataRoomException("该看板未绑定此数据集", 403);
        }
    }

    /** Only explicit component bindings count. Script strings and arbitrary config keys do not. */
    static boolean containsDataset(Collection<?> charts, String datasetCode) {
        if (charts == null) return false;
        for (Object item : charts) {
            if (!(item instanceof Map<?, ?> chart)) continue;
            Object binding = chart.get("dataset");
            if (binding instanceof Map<?, ?> dataset && datasetCode.equals(dataset.get("code"))) return true;
            Object children = chart.get("children");
            if (children instanceof Collection<?> nested && containsDataset(nested, datasetCode)) return true;
        }
        return false;
    }
}
