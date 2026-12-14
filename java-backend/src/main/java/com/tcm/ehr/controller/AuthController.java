package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.domain.dto.LoginDTO;
import com.tcm.ehr.domain.dto.RegisterDTO;
import com.tcm.ehr.domain.vo.LoginVO;
import com.tcm.ehr.service.IAuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import com.tcm.ehr.common.web.RequestUtils;

        /**
         * 认证接口：注册与登录。
         *
         * 这两个接口在 WebMvcConfig 中显式放行，其余接口一律先过 JWT 鉴权。
         *
         * <pre>
         * 前端页面：登录页 /login、注册页 /register、顶栏「退出登录」
         * 数据表：users、organizations、organization_members
         * 接口一览（方法 / 请求 / 路径）：
         *   register                      POST   /api/auth/register
         *   login                         POST   /api/auth/login
         *   logout                        POST   /api/auth/logout
         * </pre>
         */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final IAuthService authService;

    /**
     * 注册账号。只填用户名密码就只建号；同时填了组织信息就顺手建组织，建号的人当负责人。
     * 第一个注册的用户自动是系统管理员
     */
    @PostMapping("/register")
    public Result<Map<String, String>> register(@Valid @RequestBody RegisterDTO dto) {
        boolean applied = authService.register(dto.getUsername(), dto.getPassword(), dto.getCreateGroup());
        Map<String, String> data = new LinkedHashMap<>();
        data.put("username", dto.getUsername());
        data.put("role", "用户");
        data.put("groupSubmitted", String.valueOf(applied));
        return Result.ok(applied ? "课题组申请已提交，等待管理员审批" : "注册成功，请等待课题组接收", data);
    }

    /** 登录：核对用户名和密码，成功后发一个令牌，并告诉前端这个人能看哪些菜单 */
    @PostMapping("/login")
    public Result<LoginVO> login(@Valid @RequestBody LoginDTO dto) {
        return Result.ok("登录成功", authService.login(dto.getUsername(), dto.getPassword()));
    }

    /** 退出登录：把这个用户在其它设备上的令牌一起作废 */
    @PostMapping("/logout")
    public Result<Void> logout() {
        authService.logout(RequestUtils.currentUserId());
        return Result.ok("已退出登录", null);
    }
}
