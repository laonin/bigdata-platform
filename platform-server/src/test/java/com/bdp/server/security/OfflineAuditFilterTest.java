package com.bdp.server.security;

import com.bdp.common.api.ApiResponse;
import com.bdp.offline.BatchService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OfflineAuditFilterTest {
    private BdpAuditLogEntity record(String suffix, int status, ApiResponse<?> result) throws Exception {
        var audit = mock(AuditLogService.class);
        var request = new MockHttpServletRequest("POST","/api/v1/offline-tasks/batches"+suffix);
        var response = new MockHttpServletResponse();
        new AuditFilter(new ObjectMapper(),audit,true).doFilter(request,response,(req,res) -> {
            response.setStatus(status);
            if (result != null) new AuditResponseAdvice().beforeBodyWrite(result,null,null,null,
                    new ServletServerHttpRequest((HttpServletRequest) req),null);
        });
        var row = ArgumentCaptor.forClass(BdpAuditLogEntity.class);
        verify(audit).record(row.capture());
        return row.getValue();
    }

    @Test void deniedBeforeRoutingOnlyIncludesNumericAddress() throws Exception {
        var row = record("/27/cancel",403,null);
        assertEquals("OFFLINE_BATCH",row.resourceType);
        assertEquals("27",row.resourceId);
        assertEquals("CANCEL",row.action);
        assertEquals("DENIED",row.outcome);
        assertEquals("HTTP 403",row.detailMessage);
        assertNull(record("/not-an-id/cancel",403,null).resourceId);
    }

    @Test void retryLinksOriginalAndReturnedBatchWithoutClaimingANewOne() throws Exception {
        var row = record("/27/retry",200,ApiResponse.ok(32L));
        assertEquals("27",row.resourceId);
        assertEquals("RETRY",row.action);
        assertEquals("HTTP 200 retryBatch=32",row.detailMessage);
    }

    @Test void largePlanPreservesCompletePairsAndExplicitOmissionCount() throws Exception {
        var ids = LongStream.range(81000000,81000256).boxed().toList();
        var versions = ids.stream().collect(Collectors.toMap(id -> id,id -> 19));
        var row = record("",200,ApiResponse.ok(new BatchService.Preview(ids,512,"secret",71L,versions)));
        assertEquals("71",row.resourceId);
        var text = row.detailMessage;
        assertTrue(text.length()<=1024);
        assertTrue(text.matches("HTTP 200 count=512( task=[0-9]{8}@v19)+ omitted=[0-9]+"));
        int omitted = Integer.parseInt(text.substring(text.lastIndexOf('=')+1));
        assertEquals(256,text.split(" task=").length - 1 + omitted);
    }
}
