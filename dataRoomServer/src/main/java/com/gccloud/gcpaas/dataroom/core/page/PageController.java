package com.gccloud.gcpaas.dataroom.core.page;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.gccloud.gcpaas.dataroom.core.bean.PageVo;
import com.gccloud.gcpaas.dataroom.core.bean.Resp;
import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import com.gccloud.gcpaas.dataroom.core.constant.PageStatus;
import com.gccloud.gcpaas.dataroom.core.constant.PageType;
import com.gccloud.gcpaas.dataroom.core.entity.PageEntity;
import com.gccloud.gcpaas.dataroom.core.entity.PageStageEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.PageMapper;
import com.gccloud.gcpaas.dataroom.core.page.bean.BasePageConfig;
import com.gccloud.gcpaas.dataroom.core.page.bean.PageStageVo;
import com.gccloud.gcpaas.dataroom.core.page.dto.PageOfflineDto;
import com.gccloud.gcpaas.dataroom.core.page.dto.PagePublishDto;
import com.gccloud.gcpaas.dataroom.core.page.dto.PageRenameDto;
import com.gccloud.gcpaas.dataroom.core.page.dto.PageHistoryBackupDto;
import com.gccloud.gcpaas.dataroom.core.page.dto.PageHistoryRemarkDto;
import com.gccloud.gcpaas.dataroom.core.page.dto.PageStageSearchDto;
import com.gccloud.gcpaas.dataroom.core.page.dto.PageThumbnailUpdateDto;
import com.gccloud.gcpaas.dataroom.core.page.service.PageService;
import com.gccloud.gcpaas.dataroom.core.page.service.PageShareService;
import com.gccloud.gcpaas.dataroom.core.page.service.PageStageService;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import com.gccloud.gcpaas.dataroom.core.util.CodeWorker;
import com.gccloud.gcpaas.dataroom.core.util.LoginUserUtils;
import com.github.xiaoymin.knife4j.annotations.ApiSort;
import com.google.common.collect.Lists;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.shiro.authz.annotation.RequiresRoles;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService.Action;

/**
 * 页面
 */
@Slf4j
@RestController
@Controller
@Tag(name = "页面")
@ApiSort(value = 10)
@RequestMapping("/dataRoom/page")

public class PageController {
    @Resource
    private PageService pageService;
    @Resource
    private PageMapper pageMapper;
    @Resource
    private PageStageService pageStageService;
    @Resource
    private PageShareService pageShareService;
    @Resource
    private PageAccessService pageAccessService;

    /**
     * 列表查询
     *
     * @param name
     * @return
     */
    @GetMapping("/list")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Tool(name = "listPages", description = "查询页面/大屏列表。参数name为页面名称（模糊匹配，可选），parentCode为目录编码（可选）；"
            + "返回页面列表，包含id、code页面编码、name名称、pageType页面类型（page网格仪表盘/visualScreen大屏）、pageStatus状态。"
            + "修改已有页面前必须先通过该工具确认目标页面的code")
    @Operation(summary = "列表查询", description = "根据名称查询")
    @Parameters({
            @Parameter(name = "name", description = "页面名称", in = ParameterIn.QUERY),
            @Parameter(name = "parentCode", description = "目录编码", in = ParameterIn.QUERY)
    })
    public Resp<List<PageEntity>> list(
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "parentCode", required = false) String parentCode) {
        List<PageEntity> all = pageService.list(new LambdaQueryWrapper<PageEntity>()
                .orderByDesc(PageEntity::getUpdateDate));
        Set<String> visible = new HashSet<>();
        Map<String, PageEntity> byCode = all.stream().collect(Collectors.toMap(PageEntity::getCode, p -> p));
        for (PageEntity page : all) {
            page.setPermissions(pageAccessService.permissions(page));
            var permissions = page.getPermissions();
            if (!(permissions.edit() || permissions.publish() || permissions.delete() || permissions.share() || permissions.manage())) continue;
            visible.add(page.getCode());
            Set<String> visited = new HashSet<>();
            PageEntity ancestor = byCode.get(page.getParentCode());
            while (ancestor != null && ancestor.getPageType() == PageType.DIRECTORY && visited.add(ancestor.getCode())) {
                visible.add(ancestor.getCode());
                ancestor = byCode.get(ancestor.getParentCode());
            }
        }
        return Resp.success(all.stream().filter(page -> visible.contains(page.getCode()))
                .filter(page -> StringUtils.isBlank(parentCode) || StringUtils.equals(parentCode, page.getParentCode()))
                .filter(page -> StringUtils.isBlank(name) || StringUtils.containsIgnoreCase(page.getName(), name.trim()))
                .toList());
    }

    @GetMapping("/published")
    @RequiresRoles(value = DataRoomRole.SHARER)
    @Operation(summary = "我的看板", description = "只返回当前身份获授权的已发布看板")
    public Resp<List<PageEntity>> published(@RequestParam(name = "name", required = false) String name) {
        List<PageEntity> candidates = pageService.list(new LambdaQueryWrapper<PageEntity>()
                .eq(PageEntity::getPageStatus, PageStatus.PUBLISHED)
                .ne(PageEntity::getPageType, PageType.DIRECTORY)
                .like(StringUtils.isNotBlank(name), PageEntity::getName, StringUtils.trim(name))
                .orderByDesc(PageEntity::getUpdateDate));
        return Resp.success(candidates.stream().filter(page -> pageAccessService.allowed(page, Action.VIEW))
                .peek(page -> page.setPermissions(pageAccessService.permissions(page))).toList());
    }

    /**
     * 详情查询
     *
     * @param code
     * @return
     */
    @GetMapping("/detail/{code}")
    @RequiresRoles(value = DataRoomRole.SHARER)
    @Operation(summary = "详情", description = "根据编码查询")
    @Parameters({@Parameter(name = "code", description = "页面编码", in = ParameterIn.PATH)})
    public Resp<PageEntity> detail(@PathVariable("code") String code) {
        PageEntity page = pageAccessService.requirePage(code);
        page.setPermissions(pageAccessService.permissions(page));
        var permissions = page.getPermissions();
        if (!(permissions.edit() || permissions.publish() || permissions.delete() || permissions.share() || permissions.manage())) {
            pageAccessService.requireRead(code, page.getPageStatus());
        }
        return Resp.success(page);
    }

    /**
     * 新增
     *
     * @param pageEntity
     * @return
     */
    @PostMapping("/insert")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Tool(name = "newPage", description = "新增页面。参数pageEntity中name必填；pageType省略时为page，parentCode默认为root；" +
            "code为空时由服务端生成，id由服务端重新生成，pageStatus固定为design；返回页面ID与页面编码code；" +
            "本工具创建默认页面配置，组件chartList等完整配置通过updatePageConfig写入")
    
    @Operation(summary = "新增", description = "新增页面")
    @Transactional(rollbackFor = Exception.class)
    public Resp<Map<String, String>> newPage(@RequestBody PageEntity pageEntity) {
        // Audit identity and lifecycle state are always supplied by the server.
        pageEntity.setCreateUser(null);
        pageEntity.setUpdateUser(null);
        pageEntity.setCreateDate(null);
        pageEntity.setUpdateDate(null);
        pageEntity.setTenantCode(null);
        pageEntity.setDelFlag("0");
        if (StringUtils.isBlank(pageEntity.getCode())) {
            pageEntity.setCode(CodeWorker.generateCode(null));
        }
        if (StringUtils.isBlank(pageEntity.getParentCode())) {
            pageEntity.setParentCode("root");
        }
        if (pageMapper.getByCode(pageEntity.getCode()) != null) throw new DataRoomException("页面编码已存在");
        requireParent(pageEntity.getParentCode(), null);
        // 防止AI生成时自定义ID
        pageEntity.setId(null);
        pageEntity.setPageStatus(PageStatus.DESIGN);
        pageService.save(pageEntity);
        pageAccessService.grantCreator(pageEntity.getCode());
        if (PageType.DIRECTORY != pageEntity.getPageType()) {
            // 新增一个开发态
            PageStageEntity pageStage = new PageStageEntity();
            pageStage.setPageCode(pageEntity.getCode());
            pageStage.setRemark("初始化新建");
            pageStage.setPageStatus(PageStatus.DESIGN);
            pageStage.setPageType(pageEntity.getPageType());
            BasePageConfig basePageConfig = pageStageService.getDefaultPageConfig(pageEntity.getPageType().getType());
            pageStage.setPageConfig(basePageConfig);
            pageStageService.save(pageStage);
        }
        return Resp.success(Map.of("id", pageEntity.getId(), "code", pageEntity.getCode()));
    }

    /**
     * 更新
     *
     * @param pageDesignEntity
     * @return
     */
    @PostMapping("/update")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "更新", description = "更新页面")
    public Resp<String> update(@RequestBody PageEntity pageDesignEntity) {
        PageEntity original = pageService.getById(pageDesignEntity.getId());
        if (original == null) throw new DataRoomException("页面不存在", 404);
        pageAccessService.require(original.getCode(), Action.EDIT);
        requireParent(pageDesignEntity.getParentCode(), original.getCode());
        PageEntity update = new PageEntity();
        update.setId(original.getId());
        update.setCode(null);
        update.setPageStatus(null);
        update.setDelFlag(null);
        update.setName(pageDesignEntity.getName());
        update.setRemark(pageDesignEntity.getRemark());
        update.setThumbnail(pageDesignEntity.getThumbnail());
        update.setParentCode(pageDesignEntity.getParentCode());
        update.setUpdateDate(new Date());
        pageService.updateById(update);
        return Resp.success(original.getId());
    }

    /**
     * 复制页面，仅复制设计态
     *
     * @param code 页面编码
     * @return 新页面编码
     */
    @PostMapping("/copy/{code}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "复制页面", description = "根据编码复制页面设计态")
    @Parameters({@Parameter(name = "code", description = "页面编码", in = ParameterIn.PATH)})
    
    @Transactional(rollbackFor = Exception.class)
    public Resp<String> copy(@PathVariable("code") String code) {
        pageAccessService.require(code, Action.EDIT);
        PageEntity source = pageAccessService.requirePage(code);
        requireParent(source.getParentCode(), null);
        String copiedCode = pageService.copyDesign(code);
        pageAccessService.grantCreator(copiedCode);
        return Resp.success(copiedCode);
    }

    /**
     * 修改页面名称
     *
     * @param pageRenameDto
     * @return
     */
    @PostMapping("/updateName")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "修改页面名称", description = "根据编码修改页面名称")
    public Resp<Boolean> updateName(@RequestBody PageRenameDto pageRenameDto) {
        if (StringUtils.isBlank(pageRenameDto.getCode())) {
            throw new DataRoomException("页面编码不能为空");
        }
        if (StringUtils.isBlank(pageRenameDto.getName())) {
            throw new DataRoomException("页面名称不能为空");
        }
        pageAccessService.require(pageRenameDto.getCode(), Action.EDIT);
        LambdaUpdateWrapper<PageEntity> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(PageEntity::getCode, pageRenameDto.getCode());
        updateWrapper.set(PageEntity::getName, pageRenameDto.getName());
        updateWrapper.set(PageEntity::getUpdateDate, new Date());
        pageService.update(updateWrapper);
        return Resp.success(true);
    }

    /**
     * 修改页面封面
     *
     * @param dto
     * @return
     */
    @PostMapping("/updateThumbnail")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "修改页面封面", description = "根据编码修改页面封面")
    
    public Resp<Boolean> updateThumbnail(@RequestBody PageThumbnailUpdateDto dto) {
        if (dto == null || StringUtils.isBlank(dto.getCode())) {
            throw new DataRoomException("页面编码不能为空");
        }
        if (StringUtils.isBlank(dto.getThumbnail())) {
            throw new DataRoomException("封面地址不能为空");
        }
        pageAccessService.require(dto.getCode(), Action.EDIT);
        LambdaUpdateWrapper<PageEntity> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(PageEntity::getCode, dto.getCode());
        updateWrapper.set(PageEntity::getThumbnail, dto.getThumbnail());
        updateWrapper.set(PageEntity::getUpdateDate, new Date());
        boolean updated = pageService.update(updateWrapper);
        if (!updated) {
            throw new DataRoomException("页面不存在");
        }
        return Resp.success(true);
    }

    /**
     * 发布
     *
     * @param pagePublishDto
     * @return
     * @throws JsonProcessingException
     */
    @PostMapping("/publish")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "发布", description = "发布页面")
    
    @Transactional(rollbackFor = Exception.class)
    public Resp<String> publish(@RequestBody PagePublishDto pagePublishDto) throws JsonProcessingException {
        pageAccessService.require(pagePublishDto.getPageCode(), Action.PUBLISH);
        PageStageEntity design = pageStageService.getByCode(pagePublishDto.getPageCode(), PageStatus.DESIGN);
        if (design == null) throw new DataRoomException("页面设计态不存在", 404);
        // 修改发布状态
        LambdaUpdateWrapper<PageEntity> updateWrapper = new LambdaUpdateWrapper<PageEntity>()
                .set(PageEntity::getPageStatus, PageStatus.PUBLISHED)
                .set(PageEntity::getUpdateDate, new Date())
                .eq(PageEntity::getCode, pagePublishDto.getPageCode());
        pageService.update(updateWrapper);

        // 历史发布转为记录
        LambdaUpdateWrapper<PageStageEntity> pageStateUpdateWrapper = new LambdaUpdateWrapper<PageStageEntity>()
                .eq(PageStageEntity::getPageStatus, PageStatus.PUBLISHED)
                .eq(PageStageEntity::getPageCode, pagePublishDto.getPageCode())
                .set(PageStageEntity::getUpdateDate, new Date())
                .set(PageStageEntity::getRemark, "发布自动备份")
                .set(PageStageEntity::getPageStatus, PageStatus.HISTORY);
        pageStageService.update(pageStateUpdateWrapper);

        // 设计态生成发布
        PageStageEntity pageStage = pageStageService.getByCode(pagePublishDto.getPageCode(), PageStatus.DESIGN);
        PageStageEntity newPageStage = new PageStageEntity();
        BeanUtils.copyProperties(pageStage, newPageStage);
        newPageStage.setId(null);
        newPageStage.setPageStatus(PageStatus.PUBLISHED);
        newPageStage.setRemark(pagePublishDto.getRemark());
        pageStageService.save(newPageStage);
        return Resp.success(pageStage.getId());
    }

    /**
     * 取消发布
     *
     * @param pageOfflineDto
     * @return
     * @throws JsonProcessingException
     */
    @PostMapping("/offline")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "取消发布", description = "取消发布")
    
    @Transactional(rollbackFor = Exception.class)
    public Resp<Void> offline(@RequestBody PageOfflineDto pageOfflineDto) {
        pageAccessService.require(pageOfflineDto.getCode(), Action.PUBLISH);
        LambdaUpdateWrapper<PageEntity> updateWrapper = new LambdaUpdateWrapper<PageEntity>()
                .set(PageEntity::getPageStatus, PageStatus.DESIGN)
                .set(PageEntity::getUpdateDate, new Date())
                .eq(PageEntity::getCode, pageOfflineDto.getCode());
        pageService.update(updateWrapper);

        // 历史发布转为记录
        LambdaUpdateWrapper<PageStageEntity> pageStateUpdateWrapper = new LambdaUpdateWrapper<PageStageEntity>()
                .eq(PageStageEntity::getPageStatus, PageStatus.PUBLISHED)
                .eq(PageStageEntity::getPageCode, pageOfflineDto.getCode())
                .set(PageStageEntity::getUpdateDate, new Date())
                .set(PageStageEntity::getRemark, pageOfflineDto.getRemark())
                .set(PageStageEntity::getPageStatus, PageStatus.HISTORY);
        pageStageService.update(pageStateUpdateWrapper);
        return Resp.success(null);
    }

    /**
     * 删除
     *
     * @param pageCode
     * @return
     */
    @PostMapping("/delete/{code}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "删除", description = "根据编码删除")
    @Parameters({@Parameter(name = "code", description = "页面编码", in = ParameterIn.PATH)})
    @Transactional(rollbackFor = Exception.class)
    public Resp<Void> delete(@PathVariable("code") String pageCode) {
        PageEntity page = pageAccessService.requirePage(pageCode);
        pageAccessService.require(pageCode, Action.DELETE);
        if (page.getPageType() == PageType.DIRECTORY && pageService.count(new LambdaQueryWrapper<PageEntity>()
                .eq(PageEntity::getParentCode, pageCode)) > 0) throw new DataRoomException("请先移出或删除目录内的页面");
        LambdaQueryWrapper<PageStageEntity> deleteStageWrapper = new LambdaQueryWrapper<>();
        deleteStageWrapper.eq(PageStageEntity::getPageCode, pageCode);
        pageStageService.remove(deleteStageWrapper);

        LambdaQueryWrapper<PageEntity> deleteDesignWrapper = new LambdaQueryWrapper<>();
        deleteDesignWrapper.eq(PageEntity::getCode, pageCode);
        pageService.remove(deleteDesignWrapper);

        pageShareService.deleteByPageCode(pageCode);
        pageAccessService.deleteByPageCode(pageCode);

        return Resp.success(null);
    }

    /**
     * 更新页面配置、仅能更新设计态
     *
     * @param pageStage
     * @return
     */
    @PostMapping("/updatePageConfig")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Tool(name = "updatePageConfig", description = "更新页面配置。参数pageStage仅pageCode和pageConfig必填，按pageCode整体替换design设计态配置；" +
            "外层pageType、pageStatus、remark及服务端字段可省略，不用于配置写入；pageConfig内必须保留pageType判别字段，其中chartList为组件列表；" +
            "为组件绑定数据集时，除设置dataset.code外，还必须通过dataset.fields完成字段绑定，" +
            "key取自getComponentConfig返回的datasetFields中的name，value为getDatasetDetail返回的数据集字段名（outputList）数组，" +
            "只绑定数据集不绑定字段组件无法正常展示数据")
    @Operation(summary = "更新页面配置", description = "更新页面配置")
    
    public Resp<Boolean> updatePageConfig(@RequestBody PageStageEntity pageStage) {
        pageAccessService.require(pageStage.getPageCode(), Action.EDIT);
        LambdaUpdateWrapper<PageStageEntity> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.set(PageStageEntity::getPageConfig, JSON.toJSONString(pageStage.getPageConfig()));
        updateWrapper.eq(PageStageEntity::getPageCode, pageStage.getPageCode());
        updateWrapper.eq(PageStageEntity::getPageStatus, PageStatus.DESIGN);
        updateWrapper.set(PageStageEntity::getUpdateDate, new Date());
        pageStageService.update(updateWrapper);
        return Resp.success(true);
    }

    /**
     * 更新页面配置、仅能更新预览态
     *
     * @param pageStage
     * @return
     */
    @PostMapping("/updatePageConfig4Preview")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "更新页面配置", description = "更新页面配置")
    
    public Resp<Boolean> updatePageConfig4Preview(@RequestBody PageStageEntity pageStage) {
        pageAccessService.require(pageStage.getPageCode(), Action.EDIT);
        // 查看是否有预览态
        PageStageEntity pageStageEntity = pageStageService.getByCode(pageStage.getPageCode(), PageStatus.PREVIEW);
        if (pageStageEntity == null) {
            // 新增一个预览态
            PageStageEntity newPageStage = new PageStageEntity();
            newPageStage.setPageCode(pageStage.getPageCode());
            newPageStage.setRemark("初始化预览");
            newPageStage.setPageStatus(PageStatus.PREVIEW);
            newPageStage.setPageType(pageStage.getPageType());
            BasePageConfig previewPageConfig = pageStage.getPageConfig();
            if (previewPageConfig == null) {
                previewPageConfig = pageStageService.getDefaultPageConfig(pageStage.getPageType().getType());
            }
            newPageStage.setPageConfig(previewPageConfig);
            pageStageService.save(newPageStage);
        } else {
            // 更新
            LambdaUpdateWrapper<PageStageEntity> updateWrapper = new LambdaUpdateWrapper<>();
            updateWrapper.set(PageStageEntity::getPageConfig, JSON.toJSONString(pageStage.getPageConfig()));
            updateWrapper.eq(PageStageEntity::getPageCode, pageStage.getPageCode());
            updateWrapper.eq(PageStageEntity::getPageStatus, PageStatus.PREVIEW);
            updateWrapper.set(PageStageEntity::getUpdateDate, new Date());
            pageStageService.update(updateWrapper);
        }
        return Resp.success(true);
    }

    /**
     * 获取指定页面指定状态数据
     *
     * @param pageCode
     * @param pageStatusStr
     * @return
     */
    @GetMapping("/getPageConfig/{pageCode}/{pageStatus}")
    @RequiresRoles(value = DataRoomRole.SHARER)
    @Tool(name = "getPageDesignConfig", description = "获取指定页面的完整配置。参数pageCode为页面编码，pageStatus固定传design（设计态）；"
            + "返回页面完整配置（含chartList组件列表），修改已有页面前必须先调用该工具读取当前配置")
    @Operation(summary = "获取页面配置", description = "获取页面配置,仅支持获取设计态、预览态、发布态")
    
    public Resp<PageStageVo> getPageConfig(@PathVariable("pageCode") String pageCode, @PathVariable("pageStatus") String pageStatusStr) {
        PageStatus pageStatus = PageStatus.fromValue(pageStatusStr);
        pageAccessService.requireRead(pageCode, pageStatus);
        LambdaQueryWrapper<PageStageEntity> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(PageStageEntity::getPageCode, pageCode);
        queryWrapper.eq(PageStageEntity::getPageStatus, pageStatus);
        PageStageEntity stageEntity = pageStageService.getOne(queryWrapper);
        if (stageEntity == null) {
            log.error("未找到 pageCode:{} pageStatus:{} 的页面数据", pageCode, pageStatus);
            throw new DataRoomException("页面对应的数据不存在");
        }
        // 根据编码获取页面数据
        PageEntity pageEntity = pageMapper.getByCode(pageCode);
        PageStageVo stageVo = new PageStageVo();
        BeanUtils.copyProperties(stageEntity, stageVo);
        stageVo.setName(pageEntity.getName());
        // 做一些兼容性操作
        stageVo.compat();
        return Resp.success(stageVo);
    }

    /**
     * 获取页面中转状态列表
     *
     * @param stageSearch
     * @return
     * @throws ParseException
     */
    @GetMapping("/stage/list")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "历史记录", description = "根据时间、状态查询历史")
    public Resp<PageVo<PageStageEntity>> stagePage(PageStageSearchDto stageSearch) throws ParseException {
        pageAccessService.require(stageSearch.getCode(), Action.EDIT);
        Page<PageStageEntity> searchPage = new Page<>(stageSearch.getCurrent(), stageSearch.getSize());
        LambdaQueryWrapper<PageStageEntity> queryWrapper = new LambdaQueryWrapper<>();
        // 排除的字段
        List<String> excludeFields = Lists.newArrayList("pageConfig");
        queryWrapper.select(PageStageEntity.class, tableFieldInfo -> {
            if (excludeFields.contains(tableFieldInfo.getProperty())) {
                return false;
            }
            return true;
        });
        queryWrapper.eq(PageStageEntity::getPageCode, stageSearch.getCode());
        queryWrapper.eq(stageSearch.getPageStatus() != null, PageStageEntity::getPageStatus, stageSearch.getPageStatus());
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        if (StringUtils.isNotBlank(stageSearch.getStartDate())) {
            queryWrapper.ge(PageStageEntity::getCreateDate, sdf.parse(stageSearch.getStartDate()));
        }
        if (StringUtils.isNotBlank(stageSearch.getEndDate())) {
            queryWrapper.lt(PageStageEntity::getCreateDate, sdf.parse(stageSearch.getEndDate()));
        }
        queryWrapper.orderByDesc(PageStageEntity::getCreateDate, PageStageEntity::getId);
        Page<PageStageEntity> page = pageStageService.page(searchPage, queryWrapper);
        return Resp.success(PageVo.build(page));
    }

    @PostMapping("/history/backup")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "新增历史备份", description = "为设计器创建一条历史记录")
    
    public Resp<String> historyBackup(@RequestBody PageHistoryBackupDto dto) {
        pageAccessService.require(dto.getPageCode(), Action.EDIT);
        return Resp.success(pageStageService.backupHistory(dto));
    }

    @PostMapping("/history/delete/{id}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "删除历史记录", description = "根据历史记录ID删除单条历史")
    @Parameters({@Parameter(name = "id", description = "历史记录ID", in = ParameterIn.PATH)})
    
    public Resp<String> historyDelete(@PathVariable("id") String id) {
        requireStageEdit(id);
        return Resp.success(pageStageService.deleteHistoryById(id));
    }

    @PostMapping("/history/remark")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "修改历史备注", description = "根据历史记录ID修改备注")
    
    public Resp<String> historyRemark(@RequestBody PageHistoryRemarkDto dto) {
        requireStageEdit(dto.getId());
        return Resp.success(pageStageService.updateHistoryRemark(dto.getId(), dto.getRemark()));
    }

    /**
     * 删除中转记录
     *
     * @param id
     * @return
     */
    @PostMapping("/stage/delete/{id}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "删除单条历史", description = "根据主键删除历史")
    @Parameters({@Parameter(name = "id", description = "历史主键", in = ParameterIn.PATH)})
    public Resp<String> stageDelete(@PathVariable("id") String id) {
        requireStageEdit(id);
        return Resp.success(pageStageService.deleteHistoryById(id));
    }

    /**
     * 清空历史、快照记录
     *
     * @return
     */
    @PostMapping("/stage/clear/{code}/{state}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "历史清空", description = "根据页面编码清空对应历史")
    @Parameters({@Parameter(name = "code", description = "页面编码", in = ParameterIn.PATH)})
    
    public Resp<Void> stageClear(@PathVariable("code") String code, @PathVariable("state") String state) {
        pageAccessService.require(code, Action.EDIT);
        PageStatus pageStatus = PageStatus.fromValue(state);
        if (!(pageStatus == PageStatus.HISTORY || pageStatus == PageStatus.SNAPSHOT)) {
            throw new DataRoomException("状态错误");
        }
        LambdaQueryWrapper<PageStageEntity> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(PageStageEntity::getPageCode, code);
        queryWrapper.eq(PageStageEntity::getPageStatus, pageStatus);
        pageStageService.remove(queryWrapper);
        return Resp.success(null);
    }

    @PostMapping("/history/rollback/{id}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "历史回滚设计态", description = "根据历史记录快照回滚设计态")
    @Parameters({@Parameter(name = "id", description = "历史记录ID", in = ParameterIn.PATH)})
    
    public Resp<String> historyRollback(@PathVariable("id") String id) {
        requireStageEdit(id);
        return Resp.success(pageStageService.rollbackDesignByHistoryId(id));
    }

    /**
     * 回退到某个历史、快照
     *
     * @param id
     * @return
     */
    @PostMapping("/stage/rollback/{id}")
    @RequiresRoles(value = DataRoomRole.DEVELOPER)
    @Operation(summary = "回退", description = "根据历史记录回退")
    @Parameters({@Parameter(name = "id", description = "历史记录ID", in = ParameterIn.PATH)})
    
    public Resp<String> stageRollback(@PathVariable("id") String id) {
        requireStageEdit(id);
        return Resp.success(pageStageService.rollbackDesignByHistoryId(id));
    }

    private void requireStageEdit(String id) {
        PageStageEntity stage = pageStageService.getById(id);
        if (stage == null) throw new DataRoomException("历史记录不存在", 404);
        pageAccessService.require(stage.getPageCode(), Action.EDIT);
    }

    private void requireParent(String parentCode, String movingCode) {
        if (StringUtils.isBlank(parentCode) || "root".equals(parentCode)) return;
        Set<String> visited = new HashSet<>();
        String code = parentCode;
        while (StringUtils.isNotBlank(code) && !"root".equals(code)) {
            if (StringUtils.equals(code, movingCode) || !visited.add(code)) throw new DataRoomException("目录层级不能形成循环");
            PageEntity parent = pageAccessService.requirePage(code);
            if (parent.getPageType() != PageType.DIRECTORY) throw new DataRoomException("目标目录不存在");
            if (StringUtils.equals(code, parentCode)) pageAccessService.require(code, Action.EDIT);
            code = parent.getParentCode();
        }
    }

}
