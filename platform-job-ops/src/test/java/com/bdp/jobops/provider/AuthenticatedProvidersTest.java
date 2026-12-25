package com.bdp.jobops.provider;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.spi.ops.ComponentInstanceSpec;
import com.bdp.cluster.connectivity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class AuthenticatedProvidersTest {
    @Test void kafkaPassesAuthenticatedPropertiesAndReturnsPhysicalId() throws Exception {
        var admin=mock(AdminClient.class);var described=mock(DescribeClusterResult.class);
        when(admin.describeCluster()).thenReturn(described);when(described.clusterId()).thenReturn(KafkaFuture.completedFuture("physical-kafka"));
        when(described.nodes()).thenReturn(KafkaFuture.completedFuture(List.of(new Node(1,"broker",9092))));
        try(var files=new KeytabMaterializer(Path.of("target/provider-secrets"));var factory=mockStatic(AdminClient.class)) {
            factory.when(()->AdminClient.create(any(Properties.class))).thenAnswer(inv->{Properties p=inv.getArgument(0);assertEquals("SASL_PLAINTEXT",p.get("security.protocol"));assertTrue(p.get("sasl.jaas.config").toString().contains("probe-password"));return admin;});
            var s=new ComponentInstanceSpec("kafka","KAFKA","Kafka",null,1,Map.of("bootstrapServers","broker:9092","securityProtocol","SASL_PLAINTEXT","saslMechanism","PLAIN"),Map.of("saslUsername","probe-user","saslPassword","probe-password"));
            var provider=new KafkaOpsProvider(files);var report=provider.checkHealth(s);assertEquals("physical-kafka",report.getPhysicalClusterId());assertEquals("UP",report.getStatus());assertEquals("KAFKA",provider.supportedTypeCode());
            when(admin.describeCluster()).thenThrow(new IllegalStateException("password=probe-password sasl.jaas.config secret"));
            assertFalse(new ObjectMapper().findAndRegisterModules().writeValueAsString(provider.checkHealth(s)).contains("probe-password"));
        }
    }
    @Test void dorisUsesSecretFactoryAndSanitizesErrors() throws Exception {
        var factory=mock(DorisJdbcFactory.class);var conn=mock(Connection.class);var statement=mock(Statement.class);var rs=mock(ResultSet.class);
        Map<String,Object> endpoint=Map.of("feHost","doris","tlsEnabled",true),secret=Map.of("password","very-secret");
        when(factory.openConnection("doris",3,endpoint,secret)).thenReturn(conn);when(conn.createStatement()).thenReturn(statement);when(statement.executeQuery("SHOW FRONTENDS")).thenReturn(rs);when(rs.next()).thenReturn(true,false);when(rs.getString("ClusterId")).thenReturn("1001");
        var spec=new ComponentInstanceSpec("doris","DORIS","Doris",null,3,endpoint,secret);var provider=new DorisOpsProvider(factory);
        assertEquals("doris-cluster-1001",provider.checkHealth(spec).getPhysicalClusterId());verify(factory).openConnection("doris",3,endpoint,secret);
        when(factory.openConnection(anyString(),anyInt(),anyMap(),anyMap())).thenThrow(new IllegalStateException("very-secret"));assertFalse(provider.checkHealth(spec).getMessage().contains("very-secret"));
    }
    @Test void hbasePassesIndependentCredentialSpecAndSuppressesErrors() {
        var factory=mock(HBaseConfigurationFactory.class);
        doThrow(new IllegalStateException("private-keytab")).when(factory).executeWithLease(any(),any());
        var provider=new HBaseOpsProvider(factory);var spec=new ComponentInstanceSpec("hbase","HBASE","HBase",null,4,Map.of("zkQuorum","zk"),Map.of("principal","alice","keytabBase64","private-keytab"));
        assertEquals("DOWN",provider.checkHealth(spec).getStatus());
        verify(factory).executeWithLease(argThat(s->s.clusterCode().equals("hbase") && s.configVersion()==4),any());
        assertFalse(provider.checkHealth(spec).getMessage().contains("private-keytab"));
    }
    @Test void shortNestedSecretsAreScrubbed() {
        assertEquals("****** ******",ProbeReports.scrub("x nested",Map.of("password","x","nested",Map.of("key","nested"))));
    }
}
