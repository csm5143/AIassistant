package com.aiproject.aiassitant.security;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.auth.entity.SysRole;
import com.aiproject.aiassitant.module.auth.entity.SysUser;
import com.aiproject.aiassitant.module.auth.mapper.SysRoleMapper;
import com.aiproject.aiassitant.module.auth.mapper.SysUserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LocalAccessTest {
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final SysRoleMapper roles = mock(SysRoleMapper.class);
    private final JwtTokenProvider tokens = mock(JwtTokenProvider.class);

    @Test
    void establishesTheConfiguredExistingIdentity() {
        var user = new SysUser();
        user.setId("existing-owner");
        user.setUsername("owner");
        user.setStatus(1);
        var role = new SysRole();
        role.setCode("ADMIN");
        when(users.selectOne(any())).thenReturn(user);
        when(roles.selectByUserId("existing-owner")).thenReturn(List.of(role));
        when(tokens.issueLocalAccessToken("existing-owner", "owner", List.of("ADMIN"))).thenReturn("test-token");

        var access = service(true, "127.0.0.1", "none");
        var session = access.start(request("127.0.0.1", "127.0.0.1:8740", "http://localhost:5143", "1"));
        assertEquals("existing-owner", session.profile().id());
        assertEquals("test-token", session.accessToken());
        assertTrue(access.accepts(request("127.0.0.1", "localhost:8740", null, null), user, List.of("ADMIN")));
        assertFalse(access.accepts(request("127.0.0.1", "localhost:8740", null, null), user, List.of("USER")));
        assertFalse(service(false, "", "none").accepts(request("127.0.0.1", "localhost:8740", null, null), user, List.of("ADMIN")));
    }

    @Test
    void rejectsRequestsOutsideTheBrowserAndNetworkBoundary() {
        var access = service(true, "127.0.0.1", "none");
        for (var request : List.of(
                request("192.0.2.1", "localhost:8740", "http://localhost:5143", "1"),
                request("127.0.0.1", "foreign.example:8740", "http://localhost:5143", "1"),
                request("127.0.0.1", "localhost:8740", "https://foreign.example", "1"),
                request("127.0.0.1", "localhost:8740", null, "1"),
                request("127.0.0.1", "localhost:8740", "http://localhost:5143", null))) {
            assertEquals(403, assertThrows(BizException.class, () -> access.start(request)).getCode());
        }
        assertEquals(404, assertThrows(BizException.class, () -> service(false, "", "none")
                .start(request("127.0.0.1", "localhost:8740", "http://localhost:5143", "1"))).getCode());
        verifyNoInteractions(users, roles, tokens);
    }

    @Test
    void cannotEnableTheModeOnAnExposedOrForwardedListener() {
        assertThrows(IllegalStateException.class, () -> service(true, "0.0.0.0", "none"));
        assertThrows(IllegalStateException.class, () -> service(true, "127.0.0.1", "native"));
    }

    private LocalAccess service(boolean enabled, String address, String forwarded) {
        return new LocalAccess(enabled, "owner", 5143, address, forwarded, users, roles, tokens);
    }

    private MockHttpServletRequest request(String remote, String host, String origin, String marker) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        request.addHeader("Host", host);
        if (origin != null) request.addHeader("Origin", origin);
        if (marker != null) request.addHeader("X-Local-Access", marker);
        return request;
    }
}
