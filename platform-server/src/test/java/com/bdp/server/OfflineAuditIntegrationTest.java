package com.bdp.server;

import com.bdp.offline.Tasks;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = {"bdp.security.enabled=true","bdp.security.dev-mode=false",
        "spring.datasource.url=jdbc:h2:mem:offline_audit163;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "bdp.security.admin.username=audit163","bdp.scheduler.enabled=false",
        "bdp.platform.public-url=https://fixture.invalid","bdp.backfill.mode=ISOLATED_WORKER"})
@ActiveProfiles("h2")
@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class OfflineAuditIntegrationTest {
    private static final String API = "/api/v1/";
    private static final String TASK = API + "offline-tasks";
    private static final String BATCH = TASK + "/batches";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String KEY = UUID.randomUUID().toString().replace("-", "");
    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("bdp.security.admin.password", () -> PASSWORD);
        registry.add("bdp.security.master-key", () -> KEY);
    }

    @org.springframework.boot.test.mock.mockito.MockBean com.bdp.feature.service.BackfillExecutor worker;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    private MockHttpSession session;
    private Cookie cookie;

    private JsonNode call(MockHttpServletRequestBuilder request, String id, Object payload, int status) throws Exception {
        request.secure(true).cookie(cookie).header("X-XSRF-TOKEN", cookie.getValue())
                .header("X-BDP-Environment","default").header("X-Request-Id", "r163-" + id);
        if (session != null) request.session(session);
        if (payload != null) request.contentType("application/json").content(mapper.writeValueAsBytes(payload));
        var result = mvc.perform(request).andReturn();
        var response = result.getResponse();
        var body = mapper.readTree(response.getContentAsByteArray());
        assertEquals(status,response.getStatus(),id + " " + body.path("code"));
        if (session == null) {
            session = (MockHttpSession) result.getRequest().getSession(false);
            cookie = response.getCookie("XSRF-TOKEN");
        }
        return body.path("data");
    }

    @Test
    void separatesPreviewAdmissionAndCancellationWithoutLoggingDraftOrProof() throws Exception {
        cookie = mvc.perform(get(API+"auth/csrf").secure(true)).andReturn().getResponse().getCookie("XSRF-TOKEN");
        call(post(API+"auth/login"),"login",Map.of("username","audit163","password",PASSWORD),200);
        var draft = new Tasks.Draft("Offline audit",0,"fixture","PYTHON",null,"# hidden163",
                "0 0 0 * * ?","UTC",1,60,0,0,false,1,false,Map.of(),"private163","",List.of(),true);
        call(post(TASK),"control",new Tasks.Edit("control163",0,draft),200);
        long task = call(post(TASK),"task",new Tasks.Edit("audit163",0,draft),200).path("id").asLong();
        call(put(TASK+"/"+task),"edit",new Tasks.Edit("audit163",1,draft),200);
        var published = call(post(TASK+"/"+task+"/publish?revision=2"),"publish",null,200);
        assertEquals(1,published.path("publishedNo").asInt());
        ObjectNode request = mapper.createObjectNode().put("taskId",task).put("from","2024-02-29")
                .put("to","2024-02-29").put("parallel",1);
        var preview = call(post(BATCH+"/preview"),"preview",request,200);
        call(post(BATCH),"refused",request.put("fingerprint","not-a-proof"),409);
        String proof = preview.path("fingerprint").asText();
        assertFalse(proof.isBlank());
        long batch = call(post(BATCH),"submit",request.put("fingerprint",proof),200).path("id").asLong();
        assertNotEquals(task,batch);
        call(post(BATCH+"/"+batch+"/cancel"),"cancel",null,200);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM bdp_offline_task_instance",Integer.class));
        var filtered = call(get(API+"audit-logs").param("resourceType","OFFLINE_BATCH")
                .param("keyword","r163-"),"batch-filter",null,200);
        var logs = call(get(API+"audit-logs").param("keyword","r163-"),"lookup",null,200);
        Map<String,JsonNode> byId = new java.util.HashMap<>();
        logs.forEach(row -> byId.put(row.path("requestId").asText(),row));
        for (String marker : List.of(proof,"hidden163","private163","not-a-proof")) assertFalse(logs.toString().contains(marker));
        assertAll(
            () -> assertEquals(4, filtered.size()),
            () -> event(byId,"task","OFFLINE_TASK","CREATE",task,"HTTP 200"),
            () -> event(byId,"publish","OFFLINE_TASK","PUBLISH",task,"version=1"),
            () -> event(byId,"preview","OFFLINE_BATCH","PREVIEW",null,"task="+task+"@v1"),
            () -> event(byId,"submit","OFFLINE_BATCH","SUBMIT",batch,"task="+task+"@v1"),
            () -> event(byId,"cancel","OFFLINE_BATCH","CANCEL",batch,"HTTP 200"),
            () -> event(byId,"refused","OFFLINE_BATCH","SUBMIT",null,"HTTP 409"));
    }

    private static void event(Map<String,JsonNode> rows,String tag,String type,String action,Long id,String detail) {
        var row=rows.get("r163-"+tag);
        assertNotNull(row,tag);
        assertEquals("default",row.path("environmentCode").asText());
        assertEquals("audit163",row.path("actorUsername").asText());
        assertEquals(type,row.path("resourceType").asText());
        assertEquals(action,row.path("action").asText());
        assertEquals(id==null?null:id.toString(),row.path("resourceId").asText(null));
        assertTrue(row.path("detailMessage").asText().contains(detail),tag);
        assertEquals("refused".equals(tag)?"FAILED":"SUCCESS",row.path("outcome").asText());
    }
}
