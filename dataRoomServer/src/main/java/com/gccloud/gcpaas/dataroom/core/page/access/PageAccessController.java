package com.gccloud.gcpaas.dataroom.core.page.access;

import com.gccloud.gcpaas.dataroom.core.bean.Resp;
import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import com.gccloud.gcpaas.dataroom.core.page.access.dto.PageAccessSaveDto;
import jakarta.annotation.Resource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.apache.shiro.authz.annotation.RequiresRoles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Tag(name = "页面授权")
@RequestMapping("/dataRoom/page/access")
@RequiresRoles(DataRoomRole.MANAGER)
public class PageAccessController {

    @Resource
    private PageAccessService pageAccessService;

    @GetMapping("/{pageCode}")
    @Operation(summary = "查看页面授权")
    public Resp<PageAccessSaveDto> detail(@PathVariable String pageCode) {
        return Resp.success(pageAccessService.detail(pageCode));
    }

    @PostMapping("/save")
    @Operation(summary = "保存页面授权", description = "全量替换页面的用户和角色授权")
    public Resp<Void> save(@RequestBody PageAccessSaveDto dto) {
        pageAccessService.save(dto);
        return Resp.success(null);
    }

    @GetMapping("/users")
    @Operation(summary = "查询授权用户", description = "只返回账号、姓名、角色及用户ID")
    public Resp<List<PageAccessService.AccessUserView>> users(
            @RequestParam(required = false) String keyword) {
        return Resp.success(pageAccessService.users(keyword));
    }
}
