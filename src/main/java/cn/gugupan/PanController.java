package cn.gugupan;

import static cn.gugupan.Models.*;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class PanController {
    private final Accounts accounts;
    private final PanService service;
    private final RequestLimiter limiter;
    private final SessionRegistry sessions;
    private final ChunkService chunks;

    public PanController(Accounts accounts, PanService service, RequestLimiter limiter, SessionRegistry sessions, ChunkService chunks) {
        this.accounts = accounts;
        this.service = service;
        this.limiter = limiter;
        this.sessions = sessions;
        this.chunks = chunks;
    }

    @GetMapping("/auth/session")
    Map<String, Object> session(Authentication authentication, CsrfToken csrfToken) {
        boolean authenticated = authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        return Map.of("authenticated", authenticated,
                "admin", authenticated && authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")),
                "username", authenticated ? authentication.getName() : "",
                "csrfToken", csrfToken.getToken());
    }

    @GetMapping("/admin/users")
    List<MemberInfo> members() { return accounts.list(); }

    @PostMapping("/admin/users")
    void createMember(@Valid @RequestBody NewMember request) { accounts.create(request); }

    @PatchMapping("/admin/users/{username}")
    void updateMember(@PathVariable String username, @Valid @RequestBody MemberUpdate request) {
        accounts.update(username, request);
    }

    @GetMapping("/health")
    Map<String, String> health() {
        return Map.of("status", "UP");
    }

    @GetMapping("/admin/stats")
    Map<String, Object> adminStats() {
        return service.stats();
    }

    @GetMapping("/workspace/stats")
    Map<String, Object> stats() {
        return service.workspaceStats();
    }

    @GetMapping("/admin/settings")
    Settings settings() {
        return service.settings();
    }

    @PutMapping("/admin/settings")
    Settings updateSettings(@Valid @RequestBody SettingsRequest request) {
        return service.updateSettings(request);
    }

    @PostMapping({"/admin/password", "/workspace/password"})
    Map<String, Boolean> changePassword(@Valid @RequestBody ChangePasswordRequest request,
                                       HttpServletRequest http) throws IOException {
        limiter.check("password:" + http.getRemoteAddr(), 20);
        if (Accounts.owner().isEmpty()) {
            service.changePassword(request);
            for (Object principal : sessions.getAllPrincipals()) {
                if (principal instanceof org.springframework.security.core.userdetails.UserDetails user
                        && user.getUsername().equals(http.getUserPrincipal().getName()))
                    sessions.getAllSessions(principal, false).forEach(session -> session.expireNow());
            }
        } else {
            accounts.changePassword(request);
        }
        http.getSession().invalidate();
        return Map.of("ok", true);
    }

    @GetMapping({"/admin/files", "/workspace/files"})
    List<FileItem> files() {
        return service.workspaceFiles();
    }

    @PostMapping(value = {"/admin/files", "/workspace/files"}, consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    FileItem upload(@RequestParam String name, @RequestParam(required = false) Integer days,
                    HttpServletRequest request) throws IOException {
        return service.upload(request.getInputStream(), name, request.getContentLengthLong(), days, null);
    }

    @GetMapping({"/admin/files/{id}/download", "/workspace/files/{id}/download"})
    ResponseEntity<Resource> download(@PathVariable String id) {
        return downloadResponse(service.workspaceFile(id));
    }

    @DeleteMapping({"/admin/files/{id}", "/workspace/files/{id}"})
    Map<String, Boolean> delete(@PathVariable String id) throws IOException {
        service.removeWorkspaceFile(id);
        return Map.of("ok", true);
    }

    @PatchMapping({"/admin/files/{id}", "/workspace/files/{id}"})
    FileItem extend(@PathVariable String id, @Valid @RequestBody RetentionRequest request) {
        return service.extendFile(id, request.days());
    }

    @GetMapping({"/admin/links", "/workspace/links"})
    List<LinkItem> links() {
        return service.workspaceLinks();
    }

    @PostMapping({"/admin/shares", "/workspace/shares"})
    LinkItem share(@Valid @RequestBody ShareRequest request, @RequestHeader(value = "Idempotency-Key", required = false) UUID batchId) {
        return service.createShare(request, batchId);
    }

    @PostMapping("/admin/inboxes")
    LinkItem inbox(@Valid @RequestBody InboxRequest request) {
        return service.createInbox(request);
    }

    @PatchMapping("/admin/inboxes/{token}")
    LinkItem updateInbox(@PathVariable String token, @Valid @RequestBody InboxUpdate request) {
        return service.updateInbox(token, request);
    }

    @PostMapping("/admin/files/processed")
    void markProcessed(@Valid @RequestBody FileSelection selection) { service.markProcessed(selection.ids()); }

    @GetMapping("/admin/upload-tasks")
    List<PendingUpload> pending() { return chunks.pending(); }

    @DeleteMapping("/admin/upload-tasks/{id}")
    void cancelPending(@PathVariable UUID id) throws IOException { chunks.cancelPending(id.toString()); }

    @DeleteMapping({"/admin/links/{token}", "/workspace/links/{token}"})
    Map<String, Boolean> revoke(@PathVariable String token) {
        service.revokeLink(token);
        return Map.of("ok", true);
    }

    @PostMapping("/public/resolve")
    Map<String, String> resolve(@Valid @RequestBody CodeRequest request, HttpServletRequest http) {
        limiter.check("resolve:" + http.getRemoteAddr(), 40);
        LinkItem link = service.resolveCode(request.code());
        return Map.of("path", ("INBOX".equals(link.kind()) ? "/r/" : "/s/") + link.token());
    }

    @GetMapping("/public/links/{token}")
    Map<String, Object> publicLink(@PathVariable String token, HttpSession session) throws IOException {
        LinkItem link = service.activeLink(token, null);
        boolean locked = link.passwordProtected() && !hasGrant(session, token);
        Map<String, Object> result = new HashMap<>();
        result.put("link", link);
        result.put("locked", locked);
        result.put("files", !locked && !"INBOX".equals(link.kind()) ? service.shareFiles(token) : List.of());
        if (!locked && "INBOX".equals(link.kind())) {
            result.put("usage", service.inboxUsage(token));
            result.put("retentionDays", link.retentionDays() == null ? service.settings().retentionDays() : link.retentionDays());
            result.put("systemMaxFileBytes", service.settings().maxFileBytes());
        }
        if (!locked && "TEXT".equals(link.kind())) {
            List<FileItem> texts = service.shareFiles(token);
            if (texts.isEmpty()) throw new ApiException(410, "文本已过期或已删除");
            FileItem text = service.availableFile(texts.getFirst().id());
            if (text.size() > 400000) throw new ApiException(413, "文本内容过大");
            result.put("text", java.nio.file.Files.readString(service.filePath(text.id()), StandardCharsets.UTF_8));
        }
        return result;
    }

    @PostMapping("/public/links/{token}/unlock")
    Map<String, Boolean> unlock(@PathVariable String token, @Valid @RequestBody PasswordRequest request,
                               HttpServletRequest http) {
        limiter.check("unlock:" + http.getRemoteAddr(), 30);
        service.activeLink(token, null);
        if (!service.verifyLinkPassword(token, request.password())) {
            throw new ApiException(403, "访问密码不正确");
        }
        HttpSession session = http.getSession();
        synchronized (session) {
            Set<String> grants = grants(session);
            if (grants.size() >= 64) {
                grants.remove(grants.iterator().next());
            }
            grants.add(token);
            session.setAttribute("linkGrants", grants);
        }
        return Map.of("ok", true);
    }

    @GetMapping("/public/links/{token}/files/{id}")
    ResponseEntity<Resource> publicDownload(@PathVariable String token, @PathVariable String id,
                                             HttpSession session) {
        LinkItem link = service.activeLink(token, null);
        if ("INBOX".equals(link.kind())) throw new ApiException(400, "收件箱不能下载文件");
        requireGrant(link, session);
        boolean member = service.shareFiles(token).stream().anyMatch(file -> file.id().equals(id));
        if (!member) {
            throw new ApiException(404, "该分享中没有此文件");
        }
        return downloadResponse(service.availableFile(id));
    }

    @PostMapping(value = "/public/links/{token}/files", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    Map<String, Object> publicUpload(@PathVariable String token, @RequestParam String name,
                                     HttpServletRequest request) throws IOException {
        limiter.check("upload:" + request.getRemoteAddr(), 100);
        LinkItem link = service.activeLink(token, "INBOX");
        requireGrant(link, request.getSession());
        FileItem file = service.upload(request.getInputStream(), name, request.getContentLengthLong(), null, token);
        // Visitors get a receipt. They cannot use it to list or download inbox contents.
        return Map.of("name", file.name(), "size", file.size(), "received", true, "expiresAt", file.expiresAt());
    }

    @PostMapping("/admin/texts")
    LinkItem createText(@Valid @RequestBody TextRequest request) throws IOException {
        return service.createText(request);
    }

    @PostMapping({"/admin/uploads", "/workspace/uploads", "/public/links/{token}/uploads"})
    Map<String, Object> startUpload(@PathVariable(required = false) String token,
                                    @Valid @RequestBody UploadRequest request, HttpServletRequest http) throws IOException {
        checkUploadAccess(token, http);
        limiter.check("chunks:" + http.getRemoteAddr(), 100);
        return chunks.create(request, token);
    }

    @GetMapping({"/admin/uploads/{id}", "/workspace/uploads/{id}", "/public/links/{token}/uploads/{id}"})
    Map<String, Object> uploadStatus(@PathVariable(required = false) String token,
                                     @PathVariable String id, HttpServletRequest http) {
        checkUploadAccess(token, http);
        return chunks.status(id, token);
    }

    @PutMapping(value = {"/admin/uploads/{id}/parts/{index}", "/workspace/uploads/{id}/parts/{index}", "/public/links/{token}/uploads/{id}/parts/{index}"},
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    Map<String, Boolean> uploadPart(@PathVariable(required = false) String token, @PathVariable String id,
                                    @PathVariable int index, @RequestHeader("X-Chunk-SHA256") String hash,
                                    HttpServletRequest http) throws IOException {
        checkUploadAccess(token, http);
        chunks.part(id, token, index, hash, http.getInputStream());
        return Map.of("ok", true);
    }

    @PostMapping({"/admin/uploads/{id}/complete", "/workspace/uploads/{id}/complete", "/public/links/{token}/uploads/{id}/complete"})
    Map<String, Object> completeUpload(@PathVariable(required = false) String token,
                                       @PathVariable String id, HttpServletRequest http) throws IOException {
        checkUploadAccess(token, http);
        FileItem file = chunks.finish(id, token);
        return Map.of("name", file.name(), "size", file.size(), "received", true, "expiresAt", file.expiresAt());
    }

    @DeleteMapping({"/admin/uploads/{id}", "/workspace/uploads/{id}", "/public/links/{token}/uploads/{id}"})
    Map<String, Boolean> cancelUpload(@PathVariable(required = false) String token,
                                      @PathVariable String id, HttpServletRequest http) throws IOException {
        checkUploadAccess(token, http);
        chunks.cancel(id, token);
        return Map.of("ok", true);
    }

    private void checkUploadAccess(String token, HttpServletRequest http) {
        if (token != null) requireGrant(service.activeLink(token, "INBOX"), http.getSession());
    }

    @GetMapping({"/admin/files/archive", "/workspace/files/archive"})
    ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> adminArchive(@RequestParam List<String> ids) {
        if (ids.isEmpty() || ids.size() > 100) throw new ApiException(400, "请选择 1～100 个文件");
        return archive(ids.stream().distinct().map(service::workspaceFile).toList());
    }

    @GetMapping("/public/links/{token}/archive")
    ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> publicArchive(
            @PathVariable String token, HttpSession session) {
        requireGrant(service.activeLink(token, "SHARE"), session);
        List<FileItem> files = service.shareFiles(token);
        if (files.isEmpty()) throw new ApiException(410, "分享中的文件已过期或已删除");
        files.forEach(file -> service.availableFile(file.id()));
        return archive(files);
    }

    private ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> archive(List<FileItem> files) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"gugupan-files.zip\"")
                .body(output -> {
                    try (var zip = new java.util.zip.ZipOutputStream(output, StandardCharsets.UTF_8)) {
                    Set<String> names = new HashSet<>();
                    for (FileItem file : files) {
                        String name = file.name();
                        int suffix = 2;
                        while (!names.add(name.toLowerCase(Locale.ROOT))) name = "(" + suffix++ + ") " + file.name();
                        zip.putNextEntry(new java.util.zip.ZipEntry(name));
                        try (var input = java.nio.file.Files.newInputStream(service.filePath(file.id()))) {
                            input.transferTo(zip);
                        }
                        zip.closeEntry();
                    }
                    zip.finish();
                    zip.flush();
                    }
                });
    }

    private ResponseEntity<Resource> downloadResponse(FileItem file) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(file.size())
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.name(), StandardCharsets.UTF_8).build().toString())
                .body(new FileSystemResource(service.filePath(file.id())));
    }

    private void requireGrant(LinkItem link, HttpSession session) {
        if (link.passwordProtected() && !hasGrant(session, link.token())) {
            throw new ApiException(403, "请先输入访问密码");
        }
    }

    private boolean hasGrant(HttpSession session, String token) {
        synchronized (session) {
            return grants(session).contains(token);
        }
    }

    private Set<String> grants(HttpSession session) {
        Object attribute = session.getAttribute("linkGrants");
        if (attribute instanceof Set<?> existing) {
            Set<String> copy = new LinkedHashSet<>();
            existing.forEach(item -> copy.add((String) item));
            return copy;
        }
        return new LinkedHashSet<>();
    }
}
