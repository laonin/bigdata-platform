package com.bdp.server;

import com.bdp.common.domain.DatasourceType;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.doris.DorisExplorerService;
import com.bdp.explorer.hbase.sql.HBaseSqlExecutor;
import com.bdp.explorer.kafka.KafkaExplorerDtos.*;
import com.bdp.explorer.kafka.KafkaExplorerService;
import com.bdp.jobops.service.*;
import com.bdp.jobops.submitter.*;
import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.*;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "bdp.security.enabled=true", "bdp.security.dev-mode=false", "bdp.security.admin.username=root",
        "bdp.security.admin.password=initial-test-pass", "bdp.security.master-key=0123456789abcdef0123456789abcdef",
        "bdp.platform.public-url=https://control.test", "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate", "bdp.backfill.mode=ISOLATED_WORKER"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("h2")
class PlatformSecurityRbacAndWorkloadIntegrationTest extends BackfillTestAssets {
    private static final String API = "/api/v1/";
    private static final String FLINK = API + "internal/flink/";
    private static final String PASSWORD = "credential-test-value";
    @LocalServerPort int port;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired ServiceIdentityService identities;
    @MockBean HBaseSqlExecutor sql;
    @MockBean DorisExplorerService dorisExplorer;
    @MockBean KafkaExplorerService kafka;
    @MockBean KafkaLaunchSnapshotService snapshots;
    @SpyBean SessionRestFlinkJobSubmitter remote;
    private Browser admin;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping endpoints;

    @Test
    void everyBrowserBusinessEndpointHasRegisteredApiPermission() {
        var codes = jdbc.queryForList("select code from bdp_permission where kind='API'",String.class);
        endpoints.getHandlerMethods().forEach((info,method) -> {
            for (String path : info.getPatternValues()) {
                if (!path.startsWith(API) || path.startsWith(FLINK) ||
                        method.getBeanType()==com.bdp.server.security.AuthController.class) continue;
                var required = method.getMethodAnnotation(com.bdp.common.security.RequirePermission.class);
                assertNotNull(required, path);
                assertTrue(codes.contains(required.value()), path);
            }
        });
    }

    @Test
    void staleConcurrentRoleUpdateIsRejectedAtomically() throws Exception {
        long before=revision();
        Browser other=login("root","initial-test-pass");
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2);
        var gate=new java.util.concurrent.CyclicBarrier(2);
        String url=API+"rbac/roles/CONCURRENT";
        try {
            var results=workers.invokeAll(List.of(admin,other).stream().map(user ->
                (java.util.concurrent.Callable<Integer>) () -> {
                    gate.await(10,java.util.concurrent.TimeUnit.SECONDS);
                    return mvc.perform(as(user,body(put(url),Map.of("revision",before,"enabled",true,
                            "permissions",List.of("menu:ops"))))).andReturn().getResponse().getStatus();
                }).toList());
            assertEquals(Set.of(200,409), Set.of(results.get(0).get(),results.get(1).get()));
            assertEquals(before+1,revision());
            call(admin,delete(url+"?revision="+revision()),null,200);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void globalPermissionSwitchPreservesRoleAndTakesEffectOnNextRequest() throws Exception {
        var viewer = account("VIEWER");
        String url = API+"rbac/permissions/";
        long before = revision();
        var off = Map.of("revision",before,"enabled",false);
        call(viewer,put(url+"jobs:job:view"),off,403);
        call(admin,put(url+"admin:rbac:manage"),off,400);
        call(admin,put(url+"ADMIN:RBAC:MANAGE"),off,400);
        assertEquals(before,revision());
        call(viewer,get(API+"jobs"),null,200);
        call(admin,put(url+"jobs:job:view"),off,200);
        try {
            call(viewer,get(API+"jobs"),null,403);
            call(admin,put(url+"jobs:job:view"),off,409);
            assertTrue(call(admin,get(API+"rbac/audit"),null,200).toString().contains("jobs:job:view"));
        } finally {
            call(admin,put(url+"jobs:job:view"),Map.of("revision",revision(),"enabled",true),200);
        }
        call(viewer,get(API+"jobs"),null,200);
    }

    @Test
    void unmappedEnvironmentConflictAndPartialBindingAreDenied() throws Exception {
        var viewer = account("VIEWER");
        String url = API+"rbac/users/"+viewer.user().path("id").asText();
        call(admin,get(API+"unregistered-business-action"),null,403);
        call(admin,get(API+"jobs?environment=other"),null,403);
        call(viewer,post(API+"offline-tasks/batches/preview"),Map.of(),403);
        long before = revision();
        call(admin,put(url),Map.of("revision",before,"bindings",List.of(
                Map.of("envScope","ALL","roleCode","PLATFORM_OPS"),
                Map.of("envScope","999999999","roleCode","VIEWER"))),400);
        assertEquals(before,revision());
        call(viewer,get(API+"jobs"),null,200);
        call(viewer,post(API+"jobs"),Map.of(),403);
    }

    @Test
    void profileEditorCannotGrantRolesOrResetAdministrator() throws Exception {
        var viewer = account("VIEWER");
        String role = API+"rbac/roles/PROFILE_EDITOR";
        call(admin,put(role),Map.of("revision",revision(),"enabled",true,
                "permissions",List.of("admin:user:manage")),200);
        try {
            call(admin,put(API+"rbac/users/"+viewer.user().path("id").asText()),
                    Map.of("revision",revision(),"bindings",List.of(
                    Map.of("envScope","ALL","roleCode","PROFILE_EDITOR"))),200);
            call(viewer,put(API+"users/"+admin.user().path("id").asText()),Map.of("password",PASSWORD),403);
            call(viewer,post(API+"users"),Map.of("username","another","displayName","Another",
                    "password",PASSWORD,"role","ADMIN"),403);
        } finally {
            call(admin,delete(role+"?revision="+revision()),null,200);
        }
    }

    private long revision() {
        return jdbc.queryForObject("select revision from bdp_rbac_meta", Long.class);
    }

    @Test
    void scopedRolesAndRevocationApplyOnNextRequest() throws Exception {
        var viewer = account("VIEWER");
        String id = viewer.user().path("id").asText();
        jdbc.update("insert into bdp_environment(env_code,env_name) values('scope_test','Scope')");
        String env = jdbc.queryForObject("select id from bdp_environment where env_code='scope_test'",String.class);
        try {
            String role = API+"rbac/roles/SCOPED";
            var edit = Map.of("revision",revision(),"enabled",true,"permissions",
                    List.of("scheduler:task:edit","admin:rbac:manage"));
            call(admin,put(role),edit,200);
            call(admin,put(role),edit,409);
            call(admin,put(API+"rbac/users/"+id),Map.of("revision",revision(),"bindings",List.of(
                Map.of("envScope","ALL","roleCode","VIEWER"),Map.of("envScope",env,"roleCode","SCOPED"))),200);
            var current = call(viewer,get(API+"auth/me"),null,200).path("data").path("permissions");
            assertFalse(current.toString().contains("scheduler:task:edit"));
            var dev = json(expect(as(viewer,get(API+"auth/me")).with(request -> {
                request.removeHeader("X-BDP-Environment");
                request.addHeader("X-BDP-Environment","scope_test");
                return request;
            }),200)).path("data").path("permissions").toString();
            assertTrue(dev.contains("scheduler:task:edit") && dev.contains("jobs:job:view"));
            assertFalse(dev.contains("admin:rbac:manage"));
            call(admin,put(role),Map.of("revision",revision(),"enabled",false,"permissions",
                    List.of("scheduler:task:edit")),200);
            assertFalse(call(admin,get(API+"rbac/users/"+id+"?scope="+env),null,200)
                    .path("data").toString().contains("scheduler:task:edit"));
            call(admin,delete(role+"?revision="+revision()),null,200);
            assertTrue(call(admin,get(API+"rbac/audit"),null,200).path("data").size()>0);
        } finally {
            jdbc.update("delete from bdp_environment where env_code='scope_test'");
        }
    }

    @Test
    void replacingAllRolesCannotLockOutAdministrator() throws Exception {
        long before = revision();
        String current = API+"rbac/users/"+admin.user().path("id").asLong();
        call(admin,put(current),Map.of("revision",before,"bindings",List.of()),409);
        assertEquals(before, revision());
        var backup = account("ADMIN");
        call(admin,put(current),Map.of("revision",revision(),"bindings",List.of()),409);
        call(backup,get(API+"rbac"),null,200);
    }

    record Browser(MockHttpSession session, Cookie cookie, JsonNode user) {}

    private String promotionResult(MvcResult r) throws Exception {
        return r.getResponse().getStatus()+"/"+json(r).path("code").asText("-");
    }

    private List<String> raceDefaultWrites(MockHttpServletRequestBuilder left, MockHttpServletRequestBuilder right) throws Exception {
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        try {
            var both=pool.invokeAll(List.of(left,right).stream().map(req ->
                (java.util.concurrent.Callable<String>) () -> {
                    barrier.await(10,java.util.concurrent.TimeUnit.SECONDS);
                    return promotionResult(mvc.perform(req).andReturn());
                }).toList());
            return List.of(both.get(0).get(),both.get(1).get());
        } finally { pool.shutdownNow(); }
    }

    private JsonNode createPromotionFixture(String code) throws Exception {
        return call(admin,post(API+"environments"),Map.of("envCode",code,"envName","QA "+code),200).path("data");
    }


    // Other tests legitimately add environments. Start with the one-env
    // Flyway fixture so the last-default guard is independent of test order.
    @org.springframework.test.annotation.DirtiesContext(methodMode =
            org.springframework.test.annotation.DirtiesContext.MethodMode.BEFORE_METHOD)
    @Test
    void concurrentDefaultChangesRemainRecoverable() throws Exception {
        var colleague=account("ADMIN");
        String path=API+"environments/";
        long first=jdbc.queryForObject("select id from bdp_environment where env_code='default'",Long.class);
        int active=jdbc.queryForObject("select count(*) from bdp_environment where status='ACTIVE'",Integer.class);
        assertEquals(1,active);
        var last=call(admin,put(path+first),Map.of("status","DISABLED"),400);
        System.out.println("R155 default disable active="+active+" 400/"+last.path("code").asText());
        assertEquals("CANNOT_DISABLE_DEFAULT_ENV",last.path("code").asText());
        var a=createPromotionFixture("red");
        var b=createPromotionFixture("blue");
        long red=a.path("id").asLong(),blue=b.path("id").asLong();
        boolean serverError=false;
        for(int round=0;round<8;round++){
            long vr=call(admin,get(path+red),null,200).path("data").path("optVersion").asLong();
            long vb=call(admin,get(path+blue),null,200).path("data").path("optVersion").asLong();
            var responses=raceDefaultWrites(as(admin,body(put(path+red),Map.of("defaultEnv",true,"optVersion",vr))),
                as(colleague,body(put(path+blue),Map.of("defaultEnv",true,"optVersion",vb))));
            var defaults=jdbc.queryForList("select env_code from bdp_environment where status='ACTIVE' and is_default=1",String.class);
            System.out.println("R155 defaults round="+round+" HTTP="+responses+" activeDefault="+defaults);
            serverError |= responses.stream().anyMatch(s -> !s.startsWith("200/") && !s.equals("409/OPTIMISTIC_LOCK_CONFLICT"));
            assertEquals(1,defaults.size());
            assertTrue(responses.stream().anyMatch(s->s.startsWith("200/")));
            call(admin,put(path+first),Map.of("defaultEnv",true),200);
        }
        jdbc.update("insert into bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,connection_config) values(?,'lab_asset','Lab','KAFKA','{}')",red);
        var inUse=call(admin,delete(path+red),null,409);
        assertEquals("ENVIRONMENT_IN_USE",inUse.path("code").asText());
        assertEquals(1,jdbc.queryForObject("select count(*) from bdp_cluster c join bdp_environment e on e.id=c.environment_id where c.environment_id=?",Integer.class,red));
        call(admin,put(path+blue),Map.of("status","DISABLED"),200);
        call(admin,delete(path+blue),null,200);
        call(admin,get(path+blue),null,404);
        System.out.println("R155 bound cluster deletion 409/ENVIRONMENT_IN_USE joined=1 unused disable/delete 200/200 read=404");
        jdbc.update("delete from bdp_cluster where environment_id=? and cluster_code='lab_asset'",red);
        call(admin,delete(path+red),null,200);
        assertFalse(serverError,"Environment update returned 5xx");
    }

    @Test
    void epochInvalidationIsGeneric() throws Exception {
        var first=account("VIEWER");
        var second=login("viewer",PASSWORD);
        var name="viewer";
        String changed=UUID.randomUUID().toString()+"-A1";
        var pass=PASSWORD;
        var path=API+"users/"+first.user().path("id").asLong();
        for(String op:List.of("role","password","status")){
            var change=op.equals("role")?Map.of("role","OPERATOR"):op.equals("password")?
                Map.of("password",changed):Map.of("status","DISABLED");
            call(admin,put(path),change,200);
            for(var client:List.of(first,second)){
                var old=expect(as(client,get(API+"auth/me")),401);
                assertTrue(client.session().isInvalid());
                assertEquals("UNAUTHORIZED",json(old).path("code").asText());
                System.out.println("R155 "+op+" next normal user read "+promotionResult(old)+" "+json(old).path("message").asText());
            }
            if(!op.equals("status")){
                if(op.equals("password"))pass=changed;
                first=login(name,pass);
                second=login(name,pass);
            }
        }
    }
    private MockHttpServletRequestBuilder promotionScope(Browser user, MockHttpServletRequestBuilder request,String env) {
        return as(user,request).with(r->{r.removeHeader("X-BDP-Environment");r.addHeader("X-BDP-Environment",env);return r;});
    }

    @Test
    void protectEnvironmentRoleBinding() throws Exception {
        var user=account("VIEWER");
        var id=user.user().path("id").asLong();
        var bound=createPromotionFixture("bound").path("id").asText();
        call(admin,put(API+"rbac/users/"+id),Map.of("revision",revision(),"bindings",List.of(
                Map.of("envScope","ALL","roleCode","VIEWER"),Map.of("envScope",bound,"roleCode","PLATFORM_OPS"))),200);
        var response=mvc.perform(as(admin,delete(API+"environments/"+bound))).andReturn();
        var remaining=jdbc.queryForObject("select count(*) from bdp_environment where id=?",Integer.class,Long.parseLong(bound));
        var bindings=jdbc.queryForObject("select count(*) from bdp_user_role where env_scope=? and user_id=?",Integer.class,bound,id);
        System.out.println("R155 role-only reference env="+bound+" delete="+promotionResult(response)+" remaining="+remaining+" PLATFORM_OPS bindings="+bindings);
        assertEquals("409/ENVIRONMENT_IN_USE", promotionResult(response));
        assertEquals(1,remaining);
        assertEquals(1,bindings);
        call(admin,put(API+"rbac/users/"+id),Map.of("revision",revision(),"bindings",List.of(
                Map.of("envScope","ALL","roleCode","VIEWER"))),200);
        call(admin,delete(API+"environments/"+bound),null,200);
    }

    @Test
    void protectPublishedEnvironment() throws Exception {
        // Only local control-plane metadata. No master, dispatch, worker or execution.
        String area="lab_batch";
        long env=createPromotionFixture(area).path("id").asLong();
        String path=API+"offline-tasks";
        var d=new com.bdp.offline.Tasks.Draft("Sample",0,"qa","PYTHON",null,"pass",
            "0 0 0 * * *","Asia/Taipei",2,30,0,0,false,1,true,Map.of(),"","",List.of(),true);
        var created=json(expect(promotionScope(admin,body(post(path).header("X-Request-Id","r155-task"),
            new com.bdp.offline.Tasks.Edit("sample79",0,d)),area),200)).path("data");
        long task=created.path("id").asLong();
        var published=json(expect(promotionScope(admin,post(path+"/"+task+"/publish?revision="+created.path("revision").asLong())
            .header("X-Request-Id","r155-publish"),area),200)).path("data");
        assertEquals(1,published.path("publishedNo").asInt());
        System.out.println("R155 published synthetic metadata task="+task+" v1");
        var request=new java.util.HashMap<String,Object>(Map.of("taskId",task,"from","2024-02-29","to","2024-02-29",
            "cascade",false,"parallel",1,"serial",true,"selected",List.of()));
        var preview=json(expect(promotionScope(admin,body(post(path+"/batches/preview").header("X-Request-Id","r155-preview"),request),area),200)).path("data");
        request.put("fingerprint",preview.path("fingerprint").asText());
        var admitted=json(expect(promotionScope(admin,body(post(path+"/batches").header("X-Request-Id","r155-batch"),request),area),200)).path("data");
        long batch=admitted.path("id").asLong();
        assertTrue(batch>0);
        expect(promotionScope(admin,post(path+"/batches/"+batch+"/cancel").header("X-Request-Id","r155-cancel"),area),200);
        assertEquals("CANCELLED",jdbc.queryForObject("select state from bdp_offline_backfill_batch where id=?",String.class,batch));
        var deletion=mvc.perform(as(admin,delete(API+"environments/"+env))).andReturn();
        int orphan=jdbc.queryForObject("select count(*) from bdp_offline_task t left join bdp_environment e on t.environment_id=e.id where e.id is null and t.id=?",Integer.class,task);
        System.out.println("R155 published metadata env delete "+promotionResult(deletion)+" orphan tasks="+orphan);
        assertEquals(0,orphan);
        assertEquals("409/ENVIRONMENT_IN_USE",promotionResult(deletion));
        assertEquals(1,jdbc.queryForObject("select count(*) from bdp_offline_task_version where task_id=?",Integer.class,task));
        jdbc.update("delete from bdp_offline_backfill_batch where id=?",batch);
        jdbc.update("delete from bdp_offline_task_version where task_id=?",task);
        jdbc.update("delete from bdp_offline_task where id=?",task);
        call(admin,delete(API+"environments/"+env),null,200);
    }

    @BeforeEach
    void setupSecurity() throws Exception {
        for (String table : List.of("bdp_feature_load_ack", "bdp_feature_meta", "bdp_feature_draft",
                "bdp_datasource", "bdp_compute_job", "bdp_job_submission_attempt", "bdp_service_identity", "bdp_audit_log"))
            jdbc.update("delete from " + table);
        jdbc.update("delete from bdp_user_role where user_id in (select id from bdp_user where username <> 'root')");
        jdbc.update("delete from bdp_user where username <> 'root'");
        admin = login("root", "initial-test-pass");
    }

    private MvcResult expect(MockHttpServletRequestBuilder request, int status) throws Exception {
        var result = mvc.perform(request).andReturn();
        var response = result.getResponse();
        assertEquals(status, response.getStatus(), () -> {
            try { return result.getRequest().getRequestURI() + " " + mapper.readTree(response.getContentAsByteArray()).path("code"); }
            catch (Exception ex) { return result.getRequest().getRequestURI(); }
        });
        return result;
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, Object payload) throws Exception {
        return request.contentType("application/json").content(mapper.writeValueAsBytes(payload));
    }

    private Browser login(String name, String pass) throws Exception {
        var cookie = expect(get(API + "auth/csrf").secure(true), 200).getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(cookie);
        assertFalse(cookie.isHttpOnly());
        assertTrue(cookie.getSecure());
        var login = expect(body(post(API + "auth/login").secure(true).cookie(cookie).header("X-XSRF-TOKEN", cookie.getValue()),
                Map.of("username", name, "password", pass)), 200);
        var next = login.getResponse().getCookie("XSRF-TOKEN");
        assertNotEquals(cookie.getValue(), next.getValue());
        var session = (MockHttpSession) login.getRequest().getSession(false);
        assertNotNull(session);
        var user = json(login).path("data");
        assertEquals(6, user.size());
        assertTrue(user.path("authEnabled").asBoolean());
        return new Browser(session, next, user);
    }

    private MockHttpServletRequestBuilder as(Browser user, MockHttpServletRequestBuilder request) {
        return request.secure(true).session(user.session()).cookie(user.cookie())
                .header("X-BDP-Environment", "default").header("X-XSRF-TOKEN", user.cookie().getValue());
    }

    private JsonNode call(Browser user, MockHttpServletRequestBuilder request, Object payload, int status) throws Exception {
        return json(expect(as(user, payload == null ? request : body(request, payload)), status));
    }

    private Browser account(String role) throws Exception {
        String name = role.toLowerCase(Locale.ROOT);
        var created = call(admin, post(API + "users"), Map.of("username", name, "password", PASSWORD,
                "displayName", name, "role", role), 200).path("data");
        assertFalse(created.has("passwordHash"));
        assertEquals(8, created.size());
        return login(name, PASSWORD);
    }

    @Test
    void anonymousJsonLoginLogoutRotationAndReplay() throws Exception {
        for (var request : List.of(get(API + "users"), post(API + "jobs"), post(API + "features/callback/load-ack"))) {
            var result = expect(request, 401);
            assertNull(result.getResponse().getRedirectedUrl());
            assertEquals("UNAUTHORIZED", json(result).path("code").asText());
        }
        var me = (com.fasterxml.jackson.databind.node.ObjectNode) call(admin, get(API + "auth/me"), null, 200).path("data");
        assertTrue(me.remove("permissions").toString().contains("admin:rbac:manage"));
        assertTrue(me.remove("permissionVersion").asLong() > 0);
        assertEquals(admin.user(), me);
        expect(post(API + "auth/logout").session(admin.session()).cookie(admin.cookie()), 403);
        expect(post(API + "auth/login"), 403);
        var failure = expect(body(post(API + "auth/login").cookie(admin.cookie()).header("X-XSRF-TOKEN", admin.cookie().getValue()),
                Map.of("username", "root", "password", "wrong")), 401);
        assertEquals("UNAUTHORIZED", json(failure).path("code").asText());
        var logout = expect(as(admin, post(API + "auth/logout")), 200);
        assertTrue(admin.session().isInvalid());
        var fresh = logout.getResponse().getCookie("XSRF-TOKEN");
        assertNotEquals(admin.cookie().getValue(), fresh.getValue());
        var next = login("root", "initial-test-pass");
        expect(post(API + "auth/logout").session(next.session()).cookie(admin.cookie())
                .header("X-XSRF-TOKEN", admin.cookie().getValue()), 403);
        expect(post(API + "auth/logout").session(next.session()).cookie(next.cookie())
                .header("X-XSRF-TOKEN", admin.cookie().getValue()), 403);
        expect(as(next, post(API + "auth/logout")), 200);
        assertEquals(1, jdbc.queryForObject("select count(*) from bdp_audit_log where action='LOGIN' and outcome='FAILED'", Integer.class));
    }

    @Test
    void publicSpaAndMaskedFormCsrfWorkAlongsidePlainHeaders() throws Exception {
        for (String path : List.of("/", "/index.html", "/login", "/admin", "/ops", "/datasources",
                "/jobs", "/features/draft", "/explorer/kafka")) expect(get(path), 200);
        var response = expect(as(admin, get(API + "auth/csrf")), 200);
        var masked = (org.springframework.security.web.csrf.CsrfToken) response.getRequest()
                .getAttribute(org.springframework.security.web.csrf.CsrfToken.class.getName());
        assertNotEquals(admin.cookie().getValue(), masked.getToken());
        expect(post(API + "auth/logout").session(admin.session()).cookie(admin.cookie())
                .param("_csrf", masked.getToken()), 200);
    }

    @Test
    void actualServletSessionCookieAndFixationProtection() throws Exception {
        var client = HttpClient.newHttpClient();
        String base = "http://localhost:" + port + API + "auth/";
        var csrf = client.send(HttpRequest.newBuilder(URI.create(base + "csrf")).GET().build(), HttpResponse.BodyHandlers.discarding());
        String cookie = csrf.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
        String previous = null;
        for (int i = 0; i < 2; i++) {
            var response = client.send(HttpRequest.newBuilder(URI.create(base + "login"))
                    .header("Cookie", cookie + (previous == null ? "" : "; " + previous))
                    .header("X-XSRF-TOKEN", cookie.substring(cookie.indexOf('=') + 1))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(
                            Map.of("username", "root", "password", "initial-test-pass")))).build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(200, response.statusCode());
            var cookies = response.headers().allValues("set-cookie");
            String session = cookies.stream().filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElseThrow();
            assertTrue(session.contains("HttpOnly") && session.contains("SameSite=Lax") && session.contains("Secure"));
            assertNotEquals(previous, session.split(";")[0]);
            previous = session.split(";")[0];
            cookie = cookies.stream().filter(c -> c.startsWith("XSRF-TOKEN=")).findFirst().orElseThrow().split(";")[0];
        }
    }

    @Test
    void invalidatesEverySessionOnRolePasswordAndStatusChangesAndGuardsLastAdmin() throws Exception {
        var first = account("VIEWER");
        var second = login("viewer", PASSWORD);
        String url = API + "users/" + first.user().path("id").asLong();
        call(admin, put(url), Map.of("role", "OPERATOR"), 200);
        for (var browser : List.of(first, second)) {
            expect(as(browser, get(API + "auth/me")), 401);
            assertTrue(browser.session().isInvalid());
        }
        var changed = login("viewer", PASSWORD);
        call(admin, put(url), Map.of("password", "changed-test-password"), 200);
        expect(as(changed, post(API + "features/draft")), 401);
        var active = login("viewer", "changed-test-password");
        call(admin, put(url), Map.of("status", "DISABLED"), 200);
        expect(as(active, get(API + "jobs")), 401);
        String self = API + "users/" + admin.user().path("id").asLong();
        call(admin, put(self), Map.of("role", "VIEWER"), 409);
        call(admin, put(self), Map.of("status", "DISABLED"), 409);
        assertEquals(2, call(admin, get(API + "users"), null, 200).path("data").size());
    }

    @Test
    void onlyTransitionFromActiveToDisabledIsAuditedAsDisable() throws Exception {
        long id = account("VIEWER").user().path("id").asLong();
        String url = API + "users/" + id;
        var disabled = call(admin, put(url).header("X-Request-Id", "disable-user"),
                Map.of("status", "DISABLED"), 200).path("data");
        assertEquals("DISABLED", disabled.path("status").asText());
        var edited = call(admin, put(url).header("X-Request-Id", "rename-user"),
                Map.of("displayName", "Renamed", "status", "DISABLED"), 200).path("data");
        assertEquals("Renamed", edited.path("displayName").asText());
        assertEquals("DISABLED", edited.path("status").asText());
        assertEquals(List.of("DISABLE", "UPDATE"), jdbc.queryForList("""
                SELECT action FROM bdp_audit_log WHERE resource_type='USER' AND resource_id=?
                AND outcome='SUCCESS' AND request_id IN ('disable-user','rename-user') ORDER BY id
                """, String.class, Long.toString(id)));
    }

    @Test
    void viewerOpsReadsExecuteNoSqlWrites() throws Exception {
        var viewer = account("VIEWER");
        jdbc.execute("SET QUERY_STATISTICS TRUE");
        try {
            call(viewer, get(API + "ops/components"), null, 200);
            call(viewer, get(API + "ops/components/test-KAFKA/health"), null, 200);
            var statements = jdbc.queryForList(
                    "SELECT SQL_STATEMENT FROM INFORMATION_SCHEMA.QUERY_STATISTICS", String.class);
            assertTrue(statements.stream().anyMatch(s -> s.toLowerCase(Locale.ROOT).contains("bdp_cluster")));
            assertFalse(statements.stream().anyMatch(s ->
                    s.matches("(?is)\\s*(?:/\\*.*?\\*/\\s*)*(?:insert|update|delete|merge|truncate|replace)\\b.*")));
        } finally {
            jdbc.execute("SET QUERY_STATISTICS FALSE");
        }
    }

    @Test
    void viewerReadsCacheAndReadOnlyPostsButCannotMutateOrReadAdministration() throws Exception {
        var viewer = account("VIEWER");
        var before = jdbc.queryForList("select * from bdp_cluster order by id");
        int count = jdbc.queryForObject("select count(*) from bdp_audit_log", Integer.class);
        for (String route : List.of("ops/components", "ops/components/test-KAFKA/health", "ops/providers", "environments",
                "clusters", "cluster-plugins", "datasources", "jobs", "features", "ai/sessions"))
            call(viewer, get(API + route), null, 200);
        assertEquals(before, jdbc.queryForList("select * from bdp_cluster order by id"));
        assertEquals(count, jdbc.queryForObject("select count(*) from bdp_audit_log", Integer.class));
        when(sql.execute(eq(1L), eq("test-HBASE"), any())).thenReturn(
                new HBaseSqlExecutor.SqlQueryResponse("SHOW_TABLES", List.of(), List.of(), Map.of(), 0, false, 2));
        call(viewer, post(API + "explorer/hbase/test-HBASE/sql"), Map.of("sql", "SHOW TABLES"), 200);
        when(dorisExplorer.listDatabases(eq(1L), eq("test-DORIS"), eq(false))).thenReturn(List.of());
        when(dorisExplorer.executeSql(eq(1L), eq("test-DORIS"), any())).thenReturn(
                new DorisExplorerService.DorisSqlQueryResponse("SELECT", "", List.of("v"), List.of(Map.of("v", "1")), 1, false, 3));
        call(viewer, get(API + "explorer/doris/test-DORIS/databases"), null, 200);
        call(viewer, post(API + "explorer/doris/test-DORIS/sql"), Map.of("sql", "SELECT 1 AS v"), 200);
        expect(post(API + "explorer/doris/test-DORIS/sql"), 401);
        for (String route : List.of("ops/components/probe", "ops/components/test-KAFKA/probe", "features/1/verify",
                "datasources", "jobs", "features/draft", "explorer/kafka/test/topics", "explorer/kafka/test/messages",
                "explorer/kafka/test/topics/events/messages", "ai/sessions", "knowledge/features/rebuild"))
            assertEquals("FORBIDDEN", call(viewer, post(API + route), Map.of(), 403).path("code").asText());
        call(viewer, put(API + "datasources/1"), Map.of(), 403);
        call(viewer, delete(API + "datasources/1"), null, 403);
        call(viewer, patch(API + "features/1"), Map.of(), 403);
        call(viewer, get(API + "users"), null, 403);
        call(viewer, get(API + "audit-logs"), null, 403);
        var denied = call(admin, get(API + "audit-logs?actorUsername=viewer&outcome=DENIED&environmentCode=default"
                + "&resourceType=COMPONENT&keyword=probe&limit=1"), null, 200).path("data");
        assertEquals(1, denied.size());
        assertEquals("DENIED", denied.get(0).path("outcome").asText());
    }

    @Test
    void activeKafkaBindingRejectsDisableAfterPermissionCheck() throws Exception {
        var viewer = account("VIEWER");
        var operator = account("OPERATOR");
        long source = source(operator);
        activeAttempt(1, "remote189");
        String url = API + "datasources/" + source;
        var disable = Map.of("expectedVersion", 1, "status", "DISABLED", "verifyConnectivity", false);
        assertEquals("FORBIDDEN", call(viewer, put(url), disable, 403).path("code").asText());
        for (var editor : List.of(operator, admin)) {
            assertEquals("DATASOURCE_JOB_IN_USE", call(editor, put(url), disable, 409).path("code").asText());
        }
        var unchanged = call(viewer, get(url), null, 200).path("data");
        assertEquals(1, unchanged.path("version").asInt());
        assertEquals("ACTIVE", unchanged.path("status").asText());
        assertEquals("RUNNING", jdbc.queryForObject(
                "SELECT status FROM bdp_job_submission_attempt WHERE id=100", String.class));
        jdbc.update("UPDATE bdp_compute_job SET status='CANCELED' WHERE id=10");
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=100");
        assertEquals("DISABLED", call(operator, put(url), disable, 200).path("data").path("status").asText());
        assertEquals("DATASOURCE_VERSION_CONFLICT", call(admin, put(url), disable, 409).path("code").asText());
        var activate = Map.of("expectedVersion", 2, "status", "ACTIVE", "verifyConnectivity", false);
        assertEquals(3, call(operator, put(url), activate, 200).path("data").path("version").asInt());
        assets.requireActiveVerifiedDatasource(1L, source);
    }

    private long source(Browser operator) throws Exception {
        offlineId = storage(DatasourceType.DORIS, "fin_ledger");
        var offline = assets.getById(1L, offlineId);
        assertEquals("ACTIVE", offline.getStatus());
        assertTrue(offline.isPhysicalVerified());
        return bindLedger(operator);
    }

    private long bindLedger(Browser operator) throws Exception {
        hbaseSinkId = storage(DatasourceType.HBASE_SINK, "feature_results");
        var payload = Map.of("datasourceCode", "kafka_fin", "datasourceName", "Ledger",
                "datasourceType", "KAFKA", "eventFormat", "flat-json", "discriminatorField", "table_name",
                "connectionConfig", Map.of("topic", "ledger_events"),
                "schemaMetadata", Map.of("tableName", "fin_ledger", "fields", Map.of("amount", "DECIMAL")),
                "candidateDimensions", List.of("user_id"), "verifyConnectivity", false,
                "storageBinding", Map.of("offlineDatasourceId", offlineId));
        return call(operator, post(API + "datasources"), payload, 200).path("data").path("id").asLong();
    }

    private JsonNode draft(Browser operator) throws Exception {
        long source = source(operator);
        activeAttempt(2, "remote-job");
        return call(operator, post(API + "features/draft"), draftRequest(source), 200).path("data");
    }

    private Map<String, Object> draftRequest(long source) {
        return Map.of("featureCode", "ledger_total", "datasourceId", source,
                "jobId", 10, "sinkDatasourceId", hbaseSinkId, "sourceTable", "fin_ledger", "dimensions", List.of("user_id"),
                "metricType", "SUM", "windowType", "LIFETIME", "amountField", "amount");
    }

    @Test
    void verifiedClusterAloneDoesNotAuthorizeAnUncheckedOfflineSource() throws Exception {
        var operator = account("OPERATOR");
        offlineId = storage(DatasourceType.DORIS, "fin_ledger", false);
        var offline = assets.getById(1L, offlineId);
        assertEquals("PENDING_VERIFICATION", offline.getStatus());
        assertFalse(offline.isPhysicalVerified());
        long source = bindLedger(operator);
        activeAttempt(2, "remote-job");
        var response = call(operator, post(API + "features/draft"), draftRequest(source), 409);
        assertEquals("DATASOURCE_VERIFICATION_REQUIRED", response.path("code").asText());
        assertEquals(0, jdbc.queryForObject("select count(*) from bdp_feature_draft", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from bdp_feature_meta", Integer.class));
        verifyNoInteractions(executor, storageAccessor);
    }

    @Test
    void verifiedClusterDoesNotMakeAMissingDorisTableReadable() {
        var denied = assertThrows(BdpException.class, () -> storage(DatasourceType.DORIS, "missing_ledger"));
        assertEquals("DORIS_TABLE_MISSING", denied.getErrorCode());
        assertEquals(0, jdbc.queryForObject("select count(*) from bdp_datasource", Integer.class));
    }

    @Test
    void operatorTemplateAndAdminCustomScript() throws Exception {
        var operator = account("OPERATOR");
        var draft = draft(operator);
        String route = API + "features/draft/" + draft.path("draftId").asText();
        assertEquals("COMPILER_TEMPLATE", draft.path("scriptOrigin").asText());
        String python = draft.path("pythonScript").asText();
        var saved = call(operator, put(route), Map.of("expectedRevision", draft.path("revision").asInt(),
                "editedPythonScript", python), 200).path("data");
        var custom = Map.of("expectedRevision", saved.path("revision").asInt(), "editedPythonScript", python + "\n# reviewed-custom-code-marker\n");
        assertEquals("CUSTOM_SCRIPT_REQUIRES_ADMIN", call(operator, put(route), custom, 403).path("code").asText());
        assertEquals("ADMIN_CUSTOM", call(admin, put(route), custom, 200).path("data").path("scriptOrigin").asText());
        assertEquals("CUSTOM_SCRIPT_REQUIRES_ADMIN", call(operator, post(route + "/confirm"), Map.of("expectedRevision",3), 403).path("code").asText());
        assertFalse(auditRows().contains("reviewed-custom-code-marker"));
    }

    private String auditRows() throws Exception {
        return mapper.writeValueAsString(jdbc.queryForList("select * from bdp_audit_log"));
    }

    @Test
    void operatorRebackfillRejectsInvalidPersistedDigestsAtHttpBoundary() throws Exception {
        var operator = account("OPERATOR");
        var draft = draft(operator);
        var feature = call(operator, post(API + "features/draft/" + draft.path("draftId").asText() + "/confirm"),
                Map.of("expectedRevision",draft.path("revision").asInt(),"cutoffTs", 1766400000000L, "jobId", 10), 200).path("data");
        long id = feature.path("id").asLong();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=100");
        clearInvocations(executor, storageAccessor);
        for (String digest : Arrays.asList("mismatch", null, "")) {
            jdbc.update("UPDATE bdp_feature_meta SET template_digest=? WHERE id=?", digest, id);
            var before = jdbc.queryForMap("SELECT * FROM bdp_feature_meta WHERE id=?", id);
            var result = call(operator, post(API + "features/" + id + "/rebackfill"),
                    Map.of("expectedVersion",feature.path("version").asInt(),"cutoffTs", 1766400001000L), 403);
            assertEquals("CUSTOM_SCRIPT_REQUIRES_ADMIN", result.path("code").asText());
            assertEquals(before, jdbc.queryForMap("SELECT * FROM bdp_feature_meta WHERE id=?", id));
            verifyNoInteractions(executor, storageAccessor);
        }
    }

    @Test
    void operatorLimitsAdminManagementAndRedactedAudit() throws Exception {
        var operator = account("OPERATOR");
        for (String route : List.of("users", "audit-logs", "ai/sessions/archive-unclaimed", "environments",
                "clusters", "clusters/1/test-connection", "features/callback/load-ack"))
            call(operator, post(API + route), Map.of(), 403);
        for (String route : List.of("users", "audit-logs")) call(operator, get(API + route), null, 403);
        for (String route : List.of("environments/1", "clusters/1", "users/1")) {
            call(operator, put(API + route), Map.of(), 403);
            call(operator, delete(API + route), null, 403);
        }
        for (String key : List.of("jarUri", "jarPath", "k8sContainerImage", "entryClass")) {
            var field = Map.of(key, "custom-runtime");
            for (Object payload : List.of(field, Map.of("jobConfig", field)))
                assertEquals("CUSTOM_RUNTIME_ARTIFACT_REQUIRES_ADMIN",
                        call(operator, post(API + "jobs"), payload, 403).path("code").asText());
        }
        call(admin, post(API + "environments"), Map.of("envCode", "qa", "envName", "QA"), 200);
        var cluster = new HashMap<String,Object>(Map.of("clusterCode", "audit-kafka", "clusterName", "Kafka",
                "clusterType", "KAFKA", "connectionConfig", Map.of("bootstrapServers", "broker.test:9092")));
        long id = call(admin, post(API + "clusters"), cluster, 200).path("data").path("id").asLong();
        cluster.put("secretConfig", Map.of("password", "cluster-secret-marker"));
        cluster.put("unknownSensitiveKey", "ignore-this-value");
        var updated = call(admin, put(API + "clusters/" + id).header("X-Request-Id", "update-cluster"), cluster, 200);
        assertFalse(updated.toString().contains("cluster-secret-marker"));
        String encrypted = jdbc.queryForObject("select secret_config from bdp_cluster where id=?", String.class, id);
        assertTrue(encrypted.startsWith("v1:"));
        long source = source(operator);
        jdbc.update("""
                insert into bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,deployment_mode,
                    connection_config,physical_cluster_id,status,is_default)
                values (1,'test-flink','Flink','FLINK','SESSION_REST','{"deploymentMode":"SESSION_REST","restUrl":"https://flink.test"}',
                    'physical-flink','ACTIVE',1)
                """);
        doNothing().when(remote).validateCluster(any());
        when(snapshots.capture(anyList(), isNull())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("ledger_events:0", 12L), false));
        doReturn(new SubmissionResult(null, null, null, "SUBMITTING")).when(remote).submit(any());
        call(admin, post(API + "jobs"), Map.of("jobCode", "controlled", "jobName", "Controlled", "datasourceIds",
                List.of(source), "jarUri", java.nio.file.Path.of("custom.jar").toAbsolutePath().toUri().toString(), "entryClass", "custom.Entry"), 200);
        var submitted = org.mockito.ArgumentCaptor.forClass(SubmissionContext.class);
        verify(remote).submit(submitted.capture());
        assertEquals("custom.Entry", submitted.getValue().options().get("entryClass"));
        var logs = auditRows();
        assertTrue(logs.contains("LAUNCH") && logs.contains("secretConfig") && logs.contains("update-cluster"));
        for (String marker : List.of("unknownSensitiveKey", "ignore-this-value", "cluster-secret-marker", encrypted,
                "v1:", PASSWORD, "initial-test-pass", "bdp_att_", submitted.getValue().attemptToken(), "custom.Entry", "$2a$"))
            assertFalse(logs.contains(marker));
        assertFalse(jdbc.queryForObject("select job_config_json from bdp_compute_job where job_code='controlled'",
                String.class).contains(submitted.getValue().attemptToken()));
    }

    @Test
    void legacyOwnerRequiresCookieProofAndNewSessionsFollowUser() throws Exception {
        var operator = account("OPERATOR");
        String route = API + "ai/sessions";
        String id = call(operator, post(route), Map.of(), 200).path("data").path("sessionId").asText();
        String owner = "user:" + operator.user().path("id").asLong();
        assertEquals(owner, jdbc.queryForObject("select owner_key from bdp_feature_ai_session where session_id=?", String.class, id));
        call(admin, get(route + "/" + id), null, 403);
        String token = UUID.randomUUID().toString();
        String legacy = "cookie:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        jdbc.update("update bdp_feature_ai_session set owner_key=?,claimed_user_id=null where session_id=?", legacy, id);
        call(operator, post(route + "/" + id + "/claim"), Map.of("legacyOwnerKey", legacy), 403);
        call(operator, post(route + "/" + id + "/claim").cookie(new Cookie("BDP_AI_OWNER", token)), null, 200);
        assertEquals(owner, jdbc.queryForObject("select owner_key from bdp_feature_ai_session where session_id=?", String.class, id));
        String other = call(operator, post(route), Map.of(), 200).path("data").path("sessionId").asText();
        jdbc.update("update bdp_feature_ai_session set owner_key=?,claimed_user_id=null where session_id=?", legacy, other);
        call(admin, post(route + "/archive-unclaimed"), null, 200);
        assertEquals("ARCHIVED", jdbc.queryForObject("select status from bdp_feature_ai_session where session_id=?", String.class, other));
    }

    private MockHttpServletRequestBuilder workload(String path, String token, Object ack) throws Exception {
        var request = ack == null ? get(FLINK + path) : body(post(FLINK + path), ack);
        if (token != null) request.header("Authorization", "Bearer " + token);
        return request.secure(true).header("X-BDP-Environment", "ignored");
    }

    @Test
    void scopedWorkloadAndTransactionalAcksRejectStaleFailures() throws Exception {
        var operator = account("OPERATOR");
        var draft = draft(operator);
        String confirm = API + "features/draft/" + draft.path("draftId").asText() + "/confirm";
        var feature = call(operator, post(confirm), Map.of("expectedRevision",draft.path("revision").asInt(),"cutoffTs", 1766400000000L, "jobId", 10), 200).path("data");
        long featureId = feature.path("id").asLong();
        var viewer = account("VIEWER");
        call(viewer, post(API + "features/" + featureId + "/query-value"), Map.of("compositeKey", "user_id=U1"), 200);
        String oldToken = identities.issueAttemptToken(1L, 10L, 100L).token();
        long id = relaunchWithReplay();
        String token = identities.issueAttemptToken(1L, 10L, id).token();
        String base = "attempts/" + id + "/";
        var ack = new HashMap<String,Object>(Map.of("attemptId", id, "featureId", featureId, "featureVersion", 1,
                "jobId", "remote-job", "subtaskIndex", 0, "totalSubtasks", 999, "ackStatus", "SUCCESS",
                "catchupCompleted", true, "checkpointId", 7L));
        var paths = List.of(base + "bootstrap-spec", base + "metadata-snapshot", "acks");
        for (String path : paths) {
            var payload = path.equals("acks") ? ack : null;
            expect(workload(path, null, payload).session(admin.session()), 401);
            expect(workload(path, null, payload).header("Authorization", token), 401);
            expect(workload(path, "invalid", payload), 401);
            expect(workload(path, oldToken, payload), 401);
            assertEquals("HTTPS_REQUIRED_FOR_WORKLOAD_API", json(expect(workload(path, token, payload).secure(false)
                    .header("X-Forwarded-Proto", "https"), 403)).path("code").asText());
        }
        for (String endpoint : List.of("bootstrap-spec", "metadata-snapshot")) {
            assertEquals("ATTEMPT_SCOPE_MISMATCH", json(expect(workload("attempts/100/" + endpoint, token, null), 403))
                    .path("code").asText());
            var data = json(expect(workload(base + endpoint, token, null), 200)).path("data");
            if (endpoint.startsWith("bootstrap")) assertEquals(id, data.path("attemptId").asLong());
            else assertEquals(1, data.path("features").size());
        }
        expect(workload("acks", token, ack), 200);
        assertEquals(0, jdbc.queryForObject("select status from bdp_feature_meta where id=?", Integer.class, featureId));
        ack.put("subtaskIndex", 1);
        expect(workload("acks", token, ack), 200);
        expect(workload("acks", token, ack), 200);
        ack.put("ackStatus", "FAILED");
        ack.put("attemptId", 100);
        assertEquals("ATTEMPT_SCOPE_MISMATCH", json(expect(workload("acks", token, ack), 403)).path("code").asText());
        ack.put("attemptId", id);
        ack.put("featureVersion", 0);
        expect(workload("acks", token, ack), 409);
        ack.put("featureVersion", 1);
        ack.put("subtaskIndex", 2);
        expect(workload("acks", token, ack), 409);
        assertEquals(2, jdbc.queryForObject("select count(*) from bdp_feature_load_ack where ack_status='SUCCESS' and total_subtasks=2", Integer.class));
        assertEquals(1, jdbc.queryForObject("select status from bdp_feature_meta where id=?", Integer.class, featureId));
        identities.revokeTokensForAttempt(id);
        for (String path : paths) expect(workload(path, token, path.equals("acks") ? ack : null), 401);
        assertFalse(auditRows().contains(token));
    }

    @Test
    void kafkaProduceAuditsOnlyDeclaredTopLevelNames() throws Exception {
        var operator = account("OPERATOR");
        var message = new ProduceMessageRequest("kafka-key-secret-marker",
                "{\"secret\":\"kafka-payload-secret-marker\"}", null, Map.of("nested-marker", "header-marker"));
        when(kafka.produceMessage(1L, "source", "events", message))
                .thenReturn(new ProduceMessageResponse("events", 0, 123L, 456L));
        var result = call(operator, post(API + "explorer/kafka/source/topics/events/messages")
                .header("X-Request-Id", "produce-audit"), Map.of("key", message.key(), "value", message.value(),
                        "headers", message.headers()), 200);
        assertEquals(123L, result.path("data").path("offset").asLong());
        verify(kafka).produceMessage(1L, "source", "events", message);
        assertEquals("[\"headers\",\"key\",\"value\"]", jdbc.queryForObject("""
                SELECT changed_fields_json FROM bdp_audit_log WHERE request_id='produce-audit'
                AND action='PRODUCE_MESSAGE' AND outcome='SUCCESS' AND actor_username='operator'
                """, String.class));
        var logs = auditRows();
        for (String marker : List.of(message.key(), "kafka-payload-secret-marker", "nested-marker", "header-marker"))
            assertFalse(logs.contains(marker));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void businessExceptionsRedactNestedDetailsAndMessages(CapturedOutput output) throws Exception {
        var credentials = Map.of("password", "db-marker", "clientSecret", "secret-marker",
                "accessToken", "token-marker", "keytab", "keytab-marker", "Authorization", "auth-marker");
        var details = Map.of("connections", List.of(credentials), "rows", 3, "field", "topic",
                "errors", List.of("password=connection-marker", "bdp_att_attempt-marker", "v1:cipher-marker"));
        when(sql.execute(anyLong(), anyString(), any())).thenThrow(
                new BdpException("INVALID_CONNECTION", "jdbc:mysql://host/db?password=message-marker", 400, details),
                new BdpException("INVALID_TOKEN", "bdp_att_message-marker", 403, "token=detail-marker"),
                new BdpException("STORAGE_ERROR", "v1:storage-marker", 500, details));
        var result = call(admin, post(API + "explorer/hbase/test/sql"), Map.of("sql", "SHOW TABLES"), 400);
        assertEquals("INVALID_CONNECTION", result.path("code").asText());
        assertEquals("Request rejected (INVALID_CONNECTION)", result.path("message").asText());
        JsonNode data = result.path("data");
        assertEquals("topic", data.path("field").asText());
        assertEquals(3, data.path("rows").asInt());
        for (String key : credentials.keySet())
            assertEquals("***REDACTED***", data.path("connections").path(0).path(key).asText());
        assertEquals(3, data.path("errors").size());
        for (var error : data.path("errors")) assertEquals("***REDACTED***", error.asText());
        assertFalse(result.toString().contains("-marker"));
        var forbidden = call(admin, post(API + "explorer/hbase/test/sql"), Map.of("sql", "SHOW TABLES"), 403);
        assertEquals("Request rejected (INVALID_TOKEN)", forbidden.path("message").asText());
        assertEquals("***REDACTED***", forbidden.path("data").asText());
        var failure = call(admin, post(API + "explorer/hbase/test/sql"), Map.of("sql", "SHOW TABLES"), 500);
        assertEquals("Request rejected (STORAGE_ERROR)", failure.path("message").asText());
        assertTrue(failure.path("data").isNull());
        assertFalse(output.getAll().contains("-marker"));
        assertFalse(auditRows().contains("-marker"));
    }

    @Test
    void auditKeywordFiltersBeforeLimitAndReportsFullCount() throws Exception {
        jdbc.update("""
                INSERT INTO bdp_audit_log(request_id,actor_username,action,resource_type,resource_id,outcome,
                    detail_message,changed_fields_json)
                VALUES ('older-request','test-admin','REBUILD','FEATURE','old-feature','SUCCESS',
                    'older-detail','["olderField"]')
                """);
        jdbc.batchUpdate("""
                INSERT INTO bdp_audit_log(request_id,actor_username,action,resource_type,outcome)
                VALUES (?,'test-admin','UPDATE','FEATURE','SUCCESS')
                """, java.util.stream.IntStream.range(0, 1000).mapToObj(i -> new Object[]{"recent-" + i}).toList());
        var first = expect(as(admin, get(API + "audit-logs").param("actorUsername", "test-admin")
                .param("limit", "200")), 200);
        assertEquals("1001", first.getResponse().getHeader("X-Total-Count"));
        assertEquals(200, json(first).path("data").size());
        assertFalse(json(first).toString().contains("older-request"));
        for (String keyword : List.of("OLDER-REQUEST", "rebuild", "old-feature", "older-detail", "olderField")) {
            var result = call(admin, get(API + "audit-logs").param("keyword", keyword)
                    .param("resourceType", "FEATURE").param("outcome", "SUCCESS")
                    .param("actorUsername", "test-admin").param("limit", "200"), null, 200).path("data");
            assertEquals(1, result.size());
            assertEquals("older-request", result.get(0).path("requestId").asText());
        }
        for (String keyword : List.of("test-admin", "feature"))
            assertEquals(1000, call(admin, get(API + "audit-logs").param("keyword", keyword)
                    .param("limit", "1001"), null, 200).path("data").size());
    }

    @Test
    void globalErrorsReturnOnlyCorrelationId() throws Exception {
        when(sql.execute(anyLong(), anyString(), any())).thenThrow(new RuntimeException("jdbc:mysql://private/path?password=marker"));
        var result = call(admin, post(API + "explorer/hbase/test/sql").header("X-Request-Id", "safe-error-id"),
                Map.of("sql", "SHOW TABLES"), 500);
        assertEquals("Internal server error (requestId=safe-error-id)", result.path("message").asText());
        assertFalse(result.toString().contains("marker"));
    }

    @Test
    void aiModelConfigEnforcesAdminRbacAndRedactsApiKeyFromAuditLogs() throws Exception {
        var viewer = account("VIEWER");
        var operator = account("OPERATOR");

        // Authenticated users can read /ai/status and /ai/models, but ONLY ADMIN can access /ai/config*
        call(viewer, get(API + "ai/models"), null, 200);
        for (var nonAdmin : List.of(viewer, operator)) {
            call(nonAdmin, get(API + "ai/config"), null, 403);
            call(nonAdmin, put(API + "ai/config"), Map.of("provider", "disabled"), 403);
            call(nonAdmin, post(API + "ai/config/test"), Map.of("provider", "disabled"), 403);
            call(nonAdmin, delete(API + "ai/config"), null, 403);
        }

        String secretMarker = "sk-rbac-audit-never-log-me-777";
        var saved = call(admin, put(API + "ai/config").header("X-Request-Id", "ai-cfg-audit-1"),
                Map.of(
                        "optVersion", 0,
                        "provider", "disabled",
                        "verifyConnectivity", false,
                        "openai", Map.of("apiKey", secretMarker, "model", "deepseek-chat")
                ), 200);
        assertEquals("RUNTIME_OVERRIDE", saved.path("data").path("configSource").asText());
        assertFalse(saved.toString().contains(secretMarker));
        assertEquals("[\"openai\",\"optVersion\",\"provider\",\"verifyConnectivity\"]", jdbc.queryForObject("""
                SELECT changed_fields_json FROM bdp_audit_log
                WHERE request_id='ai-cfg-audit-1' AND resource_type='AI_CONFIG' AND action='UPDATE' AND outcome='SUCCESS'
                """, String.class));
        assertFalse(auditRows().contains(secretMarker));
        assertEquals("AI_OPT_VERSION_REQUIRED",
                call(admin, put(API + "ai/config"), Map.of("provider", "disabled"), 400).path("code").asText());
        assertEquals("AI_OPT_VERSION_REQUIRED",
                call(admin, delete(API + "ai/config"), null, 400).path("code").asText());
        call(admin, delete(API + "ai/config").param("optVersion", "1"), null, 200);
    }
}
