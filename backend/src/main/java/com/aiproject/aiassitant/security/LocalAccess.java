package com.aiproject.aiassitant.security;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.auth.entity.SysRole;
import com.aiproject.aiassitant.module.auth.entity.SysUser;
import com.aiproject.aiassitant.module.auth.mapper.SysRoleMapper;
import com.aiproject.aiassitant.module.auth.mapper.SysUserMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class LocalAccess {
    static final String TOKEN_TYPE = "local-access";
    private final boolean enabled;
    private final String username;
    private final int webPort;
    private final SysUserMapper users;
    private final SysRoleMapper roles;
    private final JwtTokenProvider tokens;

    public LocalAccess(@Value("${app.local-access.enabled:false}") boolean enabled,
                       @Value("${app.local-access.username:admin}") String username,
                       @Value("${app.local-access.web-port:5143}") int webPort,
                       @Value("${server.address:}") String address,
                       @Value("${server.forward-headers-strategy:none}") String forwarded,
                       SysUserMapper users, SysRoleMapper roles, JwtTokenProvider tokens) {
        if (enabled && (!"127.0.0.1".equals(address) || !"none".equalsIgnoreCase(forwarded) || username.isBlank())) {
            throw new IllegalStateException("Local access requires 127.0.0.1, no forwarded headers, and an owner username");
        }
        this.enabled = enabled;
        this.username = username;
        this.webPort = webPort;
        this.users = users;
        this.roles = roles;
        this.tokens = tokens;
    }

    public record Session(String accessToken, Profile profile) {}
    public record Profile(String id, String username, String displayName, String scope, List<String> roles) {}

    public Session start(HttpServletRequest request) {
        if (!enabled) throw BizException.notFound("本机免登录未启用");
        if (!isLocalRequest(request) || request.getHeader("Origin") == null
                || !"1".equals(request.getHeader("X-Local-Access"))) {
            throw new BizException(403, "仅允许从本机聊天界面进入");
        }
        var user = users.selectOne(Wrappers.lambdaQuery(SysUser.class).eq(SysUser::getUsername, username));
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw new BizException(409, "本机助手账号不可用，请检查本机启动配置");
        }
        var codes = roles.selectByUserId(user.getId()).stream().map(SysRole::getCode).toList();
        if (!codes.contains("ADMIN")) throw new BizException(409, "本机助手账号需要控制台权限");
        return new Session(tokens.issueLocalAccessToken(user.getId(), user.getUsername(), codes),
                new Profile(user.getId(), user.getUsername(), "本机助手", "admin", codes));
    }

    boolean accepts(HttpServletRequest request, SysUser user, List<String> roleCodes) {
        return isLocalRequest(request) && username.equals(user.getUsername()) && roleCodes.contains("ADMIN");
    }

    private boolean isLocalRequest(HttpServletRequest request) {
        if (!enabled || !"127.0.0.1".equals(request.getRemoteAddr())) return false;
        String host = request.getHeader("Host");
        if (host == null || !host.matches("(?i)(localhost|127\\.0\\.0\\.1)(:[0-9]{1,5})?")) return false;
        String origin = request.getHeader("Origin");
        return origin == null || origin.equals("http://localhost:" + webPort)
                || origin.equals("http://127.0.0.1:" + webPort);
    }
}
