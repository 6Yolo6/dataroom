package com.gccloud.gcpaas.core.page;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisMapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.gccloud.gcpaas.dataroom.core.constant.PageStatus;
import com.gccloud.gcpaas.dataroom.core.constant.PageType;
import com.gccloud.gcpaas.dataroom.core.entity.PageEntity;
import com.gccloud.gcpaas.dataroom.core.entity.PageStageEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.PageMapper;
import com.gccloud.gcpaas.dataroom.core.page.PageController;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService.Action;
import com.gccloud.gcpaas.dataroom.core.page.dto.*;
import com.gccloud.gcpaas.dataroom.core.page.service.PageService;
import com.gccloud.gcpaas.dataroom.core.page.service.PageStageService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PageControllerAccessTest {
    private final PageController controller = new PageController();
    private final PageAccessService access = mock(PageAccessService.class);
    private final PageService pages = mock(PageService.class);
    private final PageStageService stages = mock(PageStageService.class);
    private final PageMapper mapper = mock(PageMapper.class);

    @BeforeAll
    static void metadata() {
        TableInfoHelper.initTableInfo(new MybatisMapperBuilderAssistant(new MybatisConfiguration(), ""), PageEntity.class);
    }

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(controller, "pageAccessService", access);
        ReflectionTestUtils.setField(controller, "pageService", pages);
        ReflectionTestUtils.setField(controller, "pageStageService", stages);
        ReflectionTestUtils.setField(controller, "pageMapper", mapper);
    }

    @Test
    void designReadChecksAccessBeforeReadingAnyConfig() {
        doThrow(new DataRoomException("denied", 403)).when(access).requireRead("secret", PageStatus.DESIGN);
        assertThrows(DataRoomException.class, () -> controller.getPageConfig("secret", "design"));
        verifyNoInteractions(stages, mapper);
    }

    @Test
    void configWriteAndPreviewWriteCheckEditBeforeMutation() {
        doThrow(new DataRoomException("denied", 403)).when(access).require("secret", Action.EDIT);
        PageStageEntity input = new PageStageEntity();
        input.setPageCode("secret");
        assertThrows(DataRoomException.class, () -> controller.updatePageConfig(input));
        assertThrows(DataRoomException.class, () -> controller.updatePageConfig4Preview(input));
        verifyNoInteractions(stages);
    }

    @Test
    void publishCannotBePerformedWithEditAlone() {
        doThrow(new DataRoomException("denied", 403)).when(access).require("secret", Action.PUBLISH);
        PagePublishDto publish = new PagePublishDto();
        publish.setPageCode("secret");
        assertThrows(DataRoomException.class, () -> controller.publish(publish));
        PageOfflineDto offline = new PageOfflineDto();
        offline.setCode("secret");
        assertThrows(DataRoomException.class, () -> controller.offline(offline));
        verifyNoInteractions(pages, stages);
    }

    @Test
    void historyIdEndpointsAuthorizeTheActualOwningPage() {
        PageStageEntity stage = new PageStageEntity();
        stage.setPageCode("secret");
        when(stages.getById("history-id")).thenReturn(stage);
        doThrow(new DataRoomException("denied", 403)).when(access).require("secret", Action.EDIT);
        assertThrows(DataRoomException.class, () -> controller.historyRollback("history-id"));
        assertThrows(DataRoomException.class, () -> controller.stageRollback("history-id"));
        assertThrows(DataRoomException.class, () -> controller.historyDelete("history-id"));
        assertThrows(DataRoomException.class, () -> controller.stageDelete("history-id"));
        PageHistoryRemarkDto remark = new PageHistoryRemarkDto();
        remark.setId("history-id");
        assertThrows(DataRoomException.class, () -> controller.historyRemark(remark));
        verify(stages, never()).removeById(anyString());
        verify(stages, never()).rollbackDesignByHistoryId(anyString());
        verify(stages, never()).deleteHistoryById(anyString());
    }

    @Test
    void genericUpdateCannotRenameCodePublishOrChangeAuditIdentity() {
        PageEntity original = new PageEntity();
        original.setId("id"); original.setCode("actual-code");
        when(pages.getById("id")).thenReturn(original);
        PageEntity forged = new PageEntity();
        forged.setId("id"); forged.setCode("other-code"); forged.setPageStatus(PageStatus.PUBLISHED);
        forged.setCreateUser("manager"); forged.setDelFlag("1"); forged.setName("New title");
        controller.update(forged);
        verify(access).require("actual-code", Action.EDIT);
        ArgumentCaptor<PageEntity> capture = ArgumentCaptor.forClass(PageEntity.class);
        verify(pages).updateById(capture.capture());
        assertEquals("New title", capture.getValue().getName());
        assertNull(capture.getValue().getCode());
        assertNull(capture.getValue().getPageStatus());
        assertNull(capture.getValue().getDelFlag());
        assertNull(capture.getValue().getCreateUser());
    }

    @Test
    void publishedCatalogFiltersUnauthorizedPages() {
        PageEntity allowed = new PageEntity(); allowed.setCode("yes");
        PageEntity hidden = new PageEntity(); hidden.setCode("no");
        when(pages.list(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<PageEntity>>any())).thenReturn(List.of(allowed, hidden));
        when(access.allowed(allowed, Action.VIEW)).thenReturn(true);
        assertEquals(List.of(allowed), controller.published(null).getData());
    }

    @Test
    void newPageCannotSpoofCreatorAndReceivesItsOwnAcl() {
        PageEntity input = new PageEntity(); input.setCode("new-code");
        input.setPageType(PageType.DIRECTORY); input.setCreateUser("someone-else"); input.setId("forged");
        when(pages.save(any())).thenAnswer(invocation -> { ((PageEntity) invocation.getArgument(0)).setId("real-id"); return true; });
        controller.newPage(input);
        assertNull(input.getCreateUser());
        assertEquals("real-id", input.getId());
        assertEquals(PageStatus.DESIGN, input.getPageStatus());
        verify(access).grantCreator("new-code");
    }
}
