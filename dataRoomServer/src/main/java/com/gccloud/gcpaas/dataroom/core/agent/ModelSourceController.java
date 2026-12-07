package com.gccloud.gcpaas.dataroom.core.agent;

import com.gccloud.gcpaas.dataroom.core.bean.Resp;
import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import jakarta.annotation.Resource;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authz.annotation.RequiresRoles;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/dataRoom/agent/sources")
public class ModelSourceController {
    @Resource private ModelSourceService service;
    @GetMapping @RequiresRoles(DataRoomRole.DEVELOPER)
    public Resp<ModelSourceService.SourceList> list() {
        return Resp.success(service.list(SecurityUtils.getSubject().hasRole(DataRoomRole.MANAGER)));
    }
    @PostMapping("/save") @RequiresRoles(DataRoomRole.MANAGER)
    public Resp<ModelSourceService.SourceView> save(@RequestBody ModelSourceService.SourceInput input) {
        return Resp.success(service.save(input));
    }
    @PostMapping("/{id}/default") @RequiresRoles(DataRoomRole.MANAGER)
    public Resp<Boolean> setDefault(@PathVariable("id") String id) { service.setDefault(id); return Resp.success(true); }
    @PostMapping("/{id}/delete") @RequiresRoles(DataRoomRole.MANAGER)
    public Resp<Boolean> delete(@PathVariable("id") String id) { service.delete(id); return Resp.success(true); }
}
