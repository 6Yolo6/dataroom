package com.gccloud.gcpaas.dataroom.core.page.access;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import com.gccloud.gcpaas.dataroom.core.constant.PageStatus;
import com.gccloud.gcpaas.dataroom.core.constant.PageType;
import com.gccloud.gcpaas.dataroom.core.entity.PageAclEntity;
import com.gccloud.gcpaas.dataroom.core.entity.PageEntity;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.PageAclMapper;
import com.gccloud.gcpaas.dataroom.core.mapper.PageMapper;
import com.gccloud.gcpaas.dataroom.core.mapper.UserMapper;
import com.gccloud.gcpaas.dataroom.core.page.access.dto.PageAccessGrantDto;
import com.gccloud.gcpaas.dataroom.core.page.access.dto.PageAccessSaveDto;
import com.gccloud.gcpaas.dataroom.core.page.service.PageShareService;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import com.gccloud.gcpaas.dataroom.core.util.LoginUserUtils;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Page ACLs supplement the user's coarse role; they never promote that role. */
@Service
@Slf4j
public class PageAccessService {

    public enum Action { VIEW, EDIT, PUBLISH, DELETE, SHARE }

    public record AccessView(boolean view, boolean edit, boolean publish,
                             boolean delete, boolean share, boolean manage) { }

    public record AccessUserView(String id, String account, String username, String role) { }

    private static final AccessView NO_ACCESS = new AccessView(false, false, false, false, false, false);
    private static final String USER = "USER";
    private static final String ROLE = "ROLE";
    private static final Set<String> BUILTIN_ROLES = Set.of(
            DataRoomRole.MANAGER, DataRoomRole.DEVELOPER, DataRoomRole.SHARER);
    private static final int MAX_GRANTS = 500;

    @Resource
    private PageMapper pageMapper;
    @Resource
    private PageAclMapper pageAclMapper;
    @Resource
    private UserMapper userMapper;

    public PageEntity requirePage(String code) {
        if (StringUtils.isBlank(code) || code.length() > 100) {
            throw new DataRoomException("页面编码无效", 400);
        }
        PageEntity page = pageMapper.getByCode(code);
        if (page == null || "1".equals(page.getDelFlag())) {
            throw new DataRoomException("页面不存在", 404);
        }
        return page;
    }

    public void require(String pageCode, Action action) {
        requireLogin();
        if (!allowed(requirePage(pageCode), action)) {
            throw denied();
        }
    }

    public boolean allowed(PageEntity page, Action action) {
        if (action == null) {
            return false;
        }
        AccessView access = permissions(page);
        return switch (action) {
            case VIEW -> access.view();
            case EDIT -> access.edit();
            case PUBLISH -> access.publish();
            case DELETE -> access.delete();
            case SHARE -> access.share();
        };
    }

    /**
     * Returns capabilities only. Reading a page stage must also use requireRead so
     * a VIEW grant cannot expose design, history, preview or an unpublished page.
     */
    public AccessView permissions(PageEntity page) {
        LoginUser current = LoginUserUtils.getCurrentUser();
        if (page == null || StringUtils.isBlank(page.getCode()) || "1".equals(page.getDelFlag())
                || current == null || isShareUser(current)) {
            return NO_ACCESS;
        }
        Set<String> roles = inheritedRoles(current);
        boolean directory = page.getPageType() == PageType.DIRECTORY;
        if (roles.contains(DataRoomRole.MANAGER)) {
            return new AccessView(true, true, !directory, true, !directory, true);
        }
        // Local user grants always use immutable database IDs, never account names.
        if (StringUtils.isBlank(current.getId()) || roles.isEmpty()) {
            return NO_ACCESS;
        }
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        for (PageAclEntity grant : pageAclMapper.getByPageCode(page.getCode())) {
            if (USER.equals(grant.getSubjectType()) && current.getId().equals(grant.getSubjectId())
                    || ROLE.equals(grant.getSubjectType()) && roles.contains(grant.getSubjectId())) {
                actions.addAll(actions(grant));
            }
        }
        boolean developer = roles.contains(DataRoomRole.DEVELOPER);
        return new AccessView(actions.contains(Action.VIEW),
                developer && actions.contains(Action.EDIT),
                developer && !directory && actions.contains(Action.PUBLISH),
                developer && actions.contains(Action.DELETE),
                developer && !directory && actions.contains(Action.SHARE), false);
    }

    public void requireRead(String pageCode, PageStatus status) {
        LoginUser current = requireLogin();
        PageEntity page = requirePage(pageCode);
        if (isShareUser(current)) {
            // The realm has already validated the share token, expiry and IP.
            // Share principals cannot inherit any USER or ROLE ACL grant.
            Object sharedCode = current.getExtProps().get(PageShareService.SHARE_EXT_PAGE_CODE);
            if (status != PageStatus.PUBLISHED || page.getPageStatus() != PageStatus.PUBLISHED
                    || page.getPageType() == PageType.DIRECTORY
                    || !pageCode.equals(sharedCode)) {
                throw new DataRoomException("页面未发布或不存在", 404);
            }
            return;
        }
        if (status == PageStatus.PUBLISHED) {
            if (page.getPageStatus() != PageStatus.PUBLISHED || page.getPageType() == PageType.DIRECTORY) {
                throw new DataRoomException("页面未发布或不存在", 404);
            }
            if (!allowed(page, Action.VIEW)) {
                throw denied();
            }
            return;
        }
        if (status == PageStatus.DESIGN || status == PageStatus.PREVIEW) {
            if (!allowed(page, Action.EDIT)) {
                throw denied();
            }
            return;
        }
        throw denied();
    }

    /** Only the page-creation transaction may call this after saving a new page. */
    @Transactional(rollbackFor = Exception.class)
    public void grantCreator(String pageCode) {
        LoginUser current = requireLogin();
        if (!isDeveloper() || StringUtils.isBlank(current.getId())) {
            throw denied();
        }
        PageEntity page = requirePage(pageCode);
        EnumSet<Action> actions = EnumSet.allOf(Action.class);
        if (page.getPageType() == PageType.DIRECTORY) {
            actions.remove(Action.PUBLISH);
            actions.remove(Action.SHARE);
        }
        pageAclMapper.deleteForSubject(pageCode, USER, current.getId());
        pageAclMapper.insert(entity(pageCode, USER, current.getId(), actions));
    }

    /** Internal cleanup; the caller checks DELETE before removing the page. */
    @Transactional(rollbackFor = Exception.class)
    public void deleteByPageCode(String pageCode) {
        if (StringUtils.isNotBlank(pageCode)) {
            pageAclMapper.deleteByPageCode(pageCode);
        }
    }

    public boolean isDeveloper() {
        LoginUser current = LoginUserUtils.getCurrentUser();
        return current != null && !isShareUser(current)
                && inheritedRoles(current).contains(DataRoomRole.DEVELOPER);
    }

    public boolean isManager() {
        LoginUser current = LoginUserUtils.getCurrentUser();
        return current != null && !isShareUser(current)
                && inheritedRoles(current).contains(DataRoomRole.MANAGER);
    }

    public PageAccessSaveDto detail(String pageCode) {
        requireManager();
        PageEntity page = requirePage(pageCode);
        PageAccessSaveDto detail = new PageAccessSaveDto();
        detail.setPageCode(page.getCode());
        detail.setGrants(pageAclMapper.getByPageCode(pageCode).stream().map(grant -> {
            PageAccessGrantDto dto = new PageAccessGrantDto();
            dto.setSubjectType(grant.getSubjectType());
            dto.setSubjectId(grant.getSubjectId());
            dto.setPermissions(actions(grant).stream().map(Enum::name).toList());
            return dto;
        }).toList());
        return detail;
    }

    /** Validate everything before changing existing grants; an empty list revokes all. */
    @Transactional(rollbackFor = Exception.class)
    public void save(PageAccessSaveDto dto) {
        requireManager();
        if (dto == null || dto.getGrants() == null || dto.getGrants().size() > MAX_GRANTS) {
            throw new DataRoomException("授权列表不能为空，且不能超过500项", 400);
        }
        PageEntity page = requirePage(dto.getPageCode());
        List<PageAclEntity> grants = new ArrayList<>();
        Set<String> subjects = new HashSet<>();
        for (PageAccessGrantDto grant : dto.getGrants()) {
            if (grant == null || (!USER.equals(grant.getSubjectType()) && !ROLE.equals(grant.getSubjectType()))
                    || StringUtils.isBlank(grant.getSubjectId()) || grant.getSubjectId().length() > 50) {
                throw new DataRoomException("授权主体无效", 400);
            }
            String subjectKey = grant.getSubjectType() + ":" + grant.getSubjectId();
            if (!subjects.add(subjectKey)) {
                throw new DataRoomException("同一主体不能重复授权", 400);
            }
            EnumSet<Action> actions = validateActions(grant.getPermissions());
            boolean developer;
            if (ROLE.equals(grant.getSubjectType())) {
                if (!BUILTIN_ROLES.contains(grant.getSubjectId())) {
                    throw new DataRoomException("授权角色不存在", 400);
                }
                developer = !DataRoomRole.SHARER.equals(grant.getSubjectId());
            } else {
                UserEntity user = userMapper.selectById(grant.getSubjectId());
                if (user == null || "1".equals(user.getDelFlag())) {
                    throw new DataRoomException("授权用户不存在或已删除", 400);
                }
                developer = inheritedRoles(user).contains(DataRoomRole.DEVELOPER);
            }
            if (!developer && actions.stream().anyMatch(action -> action != Action.VIEW)) {
                throw new DataRoomException("访问者仅可授予查看权限，请先调整用户角色", 400);
            }
            if (page.getPageType() == PageType.DIRECTORY
                    && (actions.contains(Action.PUBLISH) || actions.contains(Action.SHARE))) {
                throw new DataRoomException("目录不支持发布或分享权限", 400);
            }
            grants.add(entity(page.getCode(), grant.getSubjectType(), grant.getSubjectId(), actions));
        }
        pageAclMapper.deleteByPageCode(page.getCode());
        for (PageAclEntity grant : grants) {
            pageAclMapper.insert(grant);
        }
    }

    public List<AccessUserView> users(String keyword) {
        requireManager();
        String search = StringUtils.trimToEmpty(keyword);
        if (search.length() > 100) {
            throw new DataRoomException("搜索条件不能超过100个字符", 400);
        }
        QueryWrapper<UserEntity> query = new QueryWrapper<UserEntity>()
                .select("id", "account", "username", "role")
                .eq("del_flag", "0")
                .orderByAsc("account", "id")
                .last("LIMIT 100");
        if (StringUtils.isNotBlank(search)) {
            query.and(term -> term.like("account", search).or().like("username", search));
        }
        return userMapper.selectList(query).stream()
                .map(user -> new AccessUserView(user.getId(), user.getAccount(), user.getUsername(), user.getRole()))
                .toList();
    }

    private void requireManager() {
        requireLogin();
        if (!isManager()) {
            throw denied();
        }
    }

    private LoginUser requireLogin() {
        LoginUser current = LoginUserUtils.getCurrentUser();
        if (current == null) {
            throw new DataRoomException("请先登录", 401);
        }
        return current;
    }

    private DataRoomException denied() {
        return new DataRoomException("无权执行该页面操作", 403);
    }

    private boolean isShareUser(LoginUser user) {
        return user.getExtProps() != null
                && Boolean.TRUE.equals(user.getExtProps().get(PageShareService.SHARE_EXT_FLAG));
    }

    private Set<String> inheritedRoles(UserEntity user) {
        Set<String> roles = new HashSet<>();
        if (StringUtils.isNotBlank(user.getRole())) {
            Arrays.stream(user.getRole().split(",")).map(String::trim)
                    .filter(BUILTIN_ROLES::contains).forEach(roles::add);
        }
        if (roles.contains(DataRoomRole.MANAGER)) {
            roles.add(DataRoomRole.DEVELOPER);
        }
        if (roles.contains(DataRoomRole.DEVELOPER)) {
            roles.add(DataRoomRole.SHARER);
        }
        return roles;
    }

    private EnumSet<Action> validateActions(List<String> permissions) {
        if (permissions == null || permissions.isEmpty() || permissions.size() > Action.values().length) {
            throw new DataRoomException("每个授权主体必须指定1至5项权限", 400);
        }
        EnumSet<Action> result = EnumSet.noneOf(Action.class);
        for (String value : permissions) {
            Action action;
            try {
                action = Action.valueOf(value == null ? "" : value);
            } catch (IllegalArgumentException exception) {
                log.debug("Rejected an unknown page ACL action");
                throw new DataRoomException("未知的页面权限: " + StringUtils.defaultString(value), 400);
            }
            if (!result.add(action)) {
                throw new DataRoomException("同一权限不能重复指定", 400);
            }
        }
        return result;
    }

    private EnumSet<Action> actions(PageAclEntity entity) {
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        if (Boolean.TRUE.equals(entity.getCanView())) actions.add(Action.VIEW);
        if (Boolean.TRUE.equals(entity.getCanEdit())) actions.add(Action.EDIT);
        if (Boolean.TRUE.equals(entity.getCanPublish())) actions.add(Action.PUBLISH);
        if (Boolean.TRUE.equals(entity.getCanDelete())) actions.add(Action.DELETE);
        if (Boolean.TRUE.equals(entity.getCanShare())) actions.add(Action.SHARE);
        return actions;
    }

    private PageAclEntity entity(String pageCode, String subjectType, String subjectId, Set<Action> actions) {
        PageAclEntity entity = new PageAclEntity();
        entity.setPageCode(pageCode);
        entity.setSubjectType(subjectType);
        entity.setSubjectId(subjectId);
        entity.setCanView(actions.contains(Action.VIEW));
        entity.setCanEdit(actions.contains(Action.EDIT));
        entity.setCanPublish(actions.contains(Action.PUBLISH));
        entity.setCanDelete(actions.contains(Action.DELETE));
        entity.setCanShare(actions.contains(Action.SHARE));
        return entity;
    }
}
