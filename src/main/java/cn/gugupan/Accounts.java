package cn.gugupan;

import static cn.gugupan.Models.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class Accounts {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final PanService pan;

    public Accounts(JdbcTemplate jdbc, PasswordEncoder passwords, PanService pan) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.pan = pan;
    }

    static final class Member extends User {
        final long revision;

        Member(String username, String hash, boolean enabled, long revision) {
            super(username, hash, enabled, true, true, true, AuthorityUtils.createAuthorityList("ROLE_MEMBER"));
            this.revision = revision;
        }
    }

    // The empty owner is reserved for existing administrator data and public inbox deliveries.
    static String owner() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_MEMBER"))) {
            return auth.getName();
        }
        return "";
    }

    Member find(String username) {
        return jdbc.query("SELECT username, password_hash, enabled, revision FROM member_accounts WHERE username = ?",
                (row, i) -> new Member(row.getString(1), row.getString(2), row.getBoolean(3), row.getLong(4)), username)
                .stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("账号不存在"));
    }

    boolean current(Member member) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM member_accounts WHERE username = ? AND enabled AND revision = ?",
                Integer.class, member.getUsername(), member.revision) == 1;
    }

    List<MemberInfo> list() {
        return jdbc.query("""
                SELECT m.username, m.enabled, m.created_at, COUNT(f.id), COALESCE(SUM(f.size_bytes), 0)
                FROM member_accounts m LEFT JOIN stored_files f ON f.owner_name = m.username
                GROUP BY m.username, m.enabled, m.created_at ORDER BY m.created_at DESC
                """, (row, i) -> new MemberInfo(row.getString(1), row.getBoolean(2), row.getLong(3), row.getLong(4), row.getLong(5)));
    }

    private String encode(String password) {
        if (password.isBlank() || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new ApiException(400, "密码不能为空，UTF-8 编码后最多 72 字节");
        return passwords.encode(password);
    }

    void create(NewMember request) {
        String username = request.username();
        String hash = encode(request.password());
        synchronized (pan.quotaLock()) {
            if (username.equalsIgnoreCase(pan.settings().username()) ||
                    jdbc.queryForObject("SELECT COUNT(*) FROM member_accounts WHERE LOWER(username) = LOWER(?)", Integer.class, username) > 0)
                throw new ApiException(409, "账号已存在");
            jdbc.update("INSERT INTO member_accounts (username, password_hash, created_at) VALUES (?, ?, ?)",
                    username, hash, System.currentTimeMillis());
        }
    }

    void update(String username, MemberUpdate request) {
        if (request.enabled() == null && request.password() == null) throw new ApiException(400, "请选择要修改的项目");
        String hash = request.password() == null ? null : encode(request.password());
        synchronized (pan.quotaLock()) {
            int count = jdbc.update("""
                    UPDATE member_accounts SET enabled = COALESCE(?, enabled),
                    password_hash = COALESCE(?, password_hash), revision = revision + 1 WHERE username = ?
                    """, request.enabled(), hash, username);
            if (count == 0) throw new ApiException(404, "账号不存在");
        }
    }

    void changePassword(ChangePasswordRequest request) {
        String username = owner();
        Member account = find(username);
        if (!passwords.matches(request.currentPassword(), account.getPassword()))
            throw new ApiException(400, "当前密码不正确");
        if (jdbc.update("UPDATE member_accounts SET password_hash = ?, revision = revision + 1 WHERE username = ? AND revision = ? AND enabled",
                encode(request.newPassword()), username, account.revision) != 1)
            throw new ApiException(409, "账号状态已改变，请重新登录");
    }
}
