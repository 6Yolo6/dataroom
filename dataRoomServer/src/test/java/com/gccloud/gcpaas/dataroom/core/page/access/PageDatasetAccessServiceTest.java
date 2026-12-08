package com.gccloud.gcpaas.dataroom.core.page.access;

import com.alibaba.fastjson2.JSON;
import com.gccloud.gcpaas.dataroom.core.constant.PageStatus;
import com.gccloud.gcpaas.dataroom.core.dataset.DatasetController;
import com.gccloud.gcpaas.dataroom.core.dataset.DatasetRunRequest;
import com.gccloud.gcpaas.dataroom.core.entity.PageStageEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.DatasetMapper;
import com.gccloud.gcpaas.dataroom.core.page.bean.VisualScreenPageConfig;
import com.gccloud.gcpaas.dataroom.core.page.service.PageStageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PageDatasetAccessServiceTest {
    private final PageAccessService access = mock(PageAccessService.class);
    private final PageStageService stages = mock(PageStageService.class);
    private final PageDatasetAccessService service = new PageDatasetAccessService();

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(service, "pageAccessService", access);
        ReflectionTestUtils.setField(service, "pageStageService", stages);
    }

    private DatasetRunRequest request() {
        DatasetRunRequest request = new DatasetRunRequest();
        request.setDatasetCode("allowed-data");
        request.setPageCode("allowed-page");
        request.setPageStatus(PageStatus.PUBLISHED);
        return request;
    }

    private void published(String json) {
        VisualScreenPageConfig config = new VisualScreenPageConfig();
        config.setChartList(JSON.parseArray(json));
        PageStageEntity stage = new PageStageEntity();
        stage.setPageConfig(config);
        when(stages.getByCode("allowed-page", PageStatus.PUBLISHED)).thenReturn(stage);
    }

    @Test
    void viewerCanRunExplicitBindingInsideNestedPublishedChart() {
        published("[{\"children\":[{\"dataset\":{\"code\":\"allowed-data\"}}]}]");
        assertDoesNotThrow(() -> service.requireRun(request()));
        verify(access).requireRead("allowed-page", PageStatus.PUBLISHED);
    }

    @Test
    void jacksonDatabaseConfigSupportsMapAndListComponentBindings() throws Exception {
        var config = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                "{\"pageType\":\"visualScreen\",\"chartList\":[{\"children\":[{\"dataset\":{\"code\":\"allowed-data\"}}]}]}",
                com.gccloud.gcpaas.dataroom.core.page.bean.BasePageConfig.class);
        PageStageEntity stage = new PageStageEntity();
        stage.setPageConfig(config);
        when(stages.getByCode("allowed-page", PageStatus.PUBLISHED)).thenReturn(stage);
        assertDoesNotThrow(() -> service.requireRun(request()));
    }

    @Test
    void missingOrNonPublishedContextCannotRun() {
        DatasetRunRequest request = request();
        request.setPageCode(null);
        assertEquals(403, assertThrows(DataRoomException.class, () -> service.requireRun(request)).getCode());
        request.setPageCode("allowed-page");
        for (PageStatus state : new PageStatus[]{PageStatus.DESIGN, PageStatus.PREVIEW, PageStatus.HISTORY, null}) {
            request.setPageStatus(state);
            assertThrows(DataRoomException.class, () -> service.requireRun(request));
        }
        verifyNoInteractions(stages);
    }

    @Test
    void revokedViewPermissionIsRecheckedBeforeEveryQuery() {
        doThrow(new DataRoomException("denied", 403)).when(access).requireRead(anyString(), any());
        assertThrows(DataRoomException.class, () -> service.requireRun(request()));
        verifyNoInteractions(stages);
    }

    @Test
    void guessedCodesAndScriptTextDoNotGrantDatasetAccess() {
        published("[{\"dataset\":{\"code\":\"different\"},\"props\":{\"dataset\":{\"code\":\"allowed-data\"}},\"script\":\"allowed-data\"}]");
        assertEquals(403, assertThrows(DataRoomException.class, () -> service.requireRun(request())).getCode());
    }

    @Test
    void unpublishedMissingStageCannotRun() {
        assertEquals(403, assertThrows(DataRoomException.class, () -> service.requireRun(request())).getCode());
    }

    @Test
    void trustedDataDeveloperRetainsStandaloneDatasetExecution() {
        when(access.isDeveloper()).thenReturn(true);
        DatasetRunRequest request = request();
        request.setPageCode(null);
        request.setPageStatus(null);
        assertDoesNotThrow(() -> service.requireRun(request));
        verify(access, never()).requireRead(any(), any());
        verifyNoInteractions(stages);
    }

    @Test
    void controllerDeniesBeforeFetchingOrExecutingDataset() {
        DatasetController controller = new DatasetController();
        DatasetMapper mapper = mock(DatasetMapper.class);
        ReflectionTestUtils.setField(controller, "datasetMapper", mapper);
        ReflectionTestUtils.setField(controller, "pageDatasetAccessService", service);
        DatasetRunRequest request = request();
        request.setPageCode(null);
        assertThrows(DataRoomException.class, () -> controller.run(request));
        verifyNoInteractions(mapper);
    }
}
