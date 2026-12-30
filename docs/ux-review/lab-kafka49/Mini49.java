import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.*;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.source.WorkloadKafkaSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.configuration.Configuration;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class Mini49 {
    static final String topic="qa49-flink-"+UUID.randomUUID().toString().substring(0,8);
    static final AtomicInteger requests=new AtomicInteger();
    static HttpsServer serve(FlinkBootstrapSpecDto dto) throws Exception {
        var ks=KeyStore.getInstance("PKCS12");
        ks.load(null,null);
        var cert=CertificateFactory.getInstance("X.509").generateCertificate(
            new ByteArrayInputStream(Files.readAllBytes(Path.of("keys/broker.crt"))));
        String pem=Files.readString(Path.of("keys/broker.key")).replaceAll("-----[^-]*-----","").trim();
        var key=KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem)));
        var pass=UUID.randomUUID().toString().toCharArray();
        ks.setKeyEntry("https",key,pass,new java.security.cert.Certificate[]{cert});
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(ks,pass);
        var tls=SSLContext.getInstance("TLS");
        tls.init(km.getKeyManagers(),null,null);
        String token=UUID.randomUUID().toString();
        Files.writeString(Path.of("keys/synthetic"),token);
        var server=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),4);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        byte[] reply=new ObjectMapper().writeValueAsBytes(Map.of("code","OK","data",dto));
        server.createContext("/api/v1/internal/flink/attempts/49/bootstrap-spec",x->{
            try(x){
                if(!("Bearer "+token).equals(x.getRequestHeaders().getFirst("Authorization"))) {
                    x.sendResponseHeaders(401,-1); return;
                }
                requests.incrementAndGet();
                x.getResponseHeaders().set("Content-Type","application/json");
                x.sendResponseHeaders(200,reply.length);
                x.getResponseBody().write(reply);
            }
        });
        server.start();
        return server;
    }
    static void put(KafkaProducer<String,String> out,int part,String city) throws Exception {
        String row=city==null?null:"{\"table_name\":\"orders\",\"city\":\""+city+"\"}";
        var r=out.send(new ProducerRecord<>(topic,part,"訂單",row)).get();
        System.out.println("input "+part+"@"+r.offset()+" "+city);
    }
    static String show(UnifiedEvent x) {
        if(!x.getSourceTopic().startsWith("qa49-flink-")) throw new AssertionError();
        return x.getSourcePartition()+"@"+x.getSourceOffset()+"="+
            (x.getDatasourceId()<0?"position":x.getDatasourceId()+"/"+x.getTableName()+"/"+x.getFields().get("city"));
    }
    public static void main(String[] args) throws Exception {
        if(!"1".equals(System.getenv("LAB_K49"))) throw new AssertionError();
        Path ca=Path.of("keys/ca.crt").toAbsolutePath();
        Map<String,String> props=Map.of("bootstrap.servers","127.0.0.1:19048","security.protocol","SSL",
           "ssl.truststore.type","PEM","ssl.truststore.certificates",Files.readString(ca));
        var conf=new Properties();
        conf.putAll(props);
        try(var admin=AdminClient.create(conf);
            var producer=new KafkaProducer<String,String>(conf,new StringSerializer(),new StringSerializer())){
            admin.createTopics(List.of(new NewTopic(topic,3,(short)1))).all().get();
            put(producer,0,"臺中"); put(producer,0,null); put(producer,1,"上海");
            var dto=new FlinkBootstrapSpecDto();
            dto.setAttemptId(49); dto.setJobId(49); dto.setKafkaClusterCode("qa49"); dto.setKafkaConfigVersion(1);
            dto.setKafkaClientProperties(props);
            dto.setTopicBindings(List.of(new TopicSourceBindingDto(topic,49L,"qa49","flat-json","table_name")));
            dto.setEndOffsetsAtLaunch(Map.of(topic+":0",2L,topic+":1",1L,topic+":2",0L));
            var server=serve(dto);
            try {
                var cp=new ControlPlaneClientConfig("https://127.0.0.1:"+server.getAddress().getPort(),49,
                    Path.of("keys/synthetic").toAbsolutePath().toString(),ca.toString(),300,10000);
                var src=new WorkloadKafkaSource(dto,cp,topic+"-group","earliest");
                Configuration cfg=new Configuration();
                cfg.setString("rest.bind-address","127.0.0.1");
                cfg.setString("rest.port","0");
                cfg.setString("jobmanager.bind-host","127.0.0.1");
                cfg.setString("taskmanager.bind-host","127.0.0.1");
                cfg.setString("taskmanager.memory.network.min","32 mb");
                cfg.setString("taskmanager.memory.network.max","32 mb");
                cfg.setString("taskmanager.memory.managed.size","40 mb");
                cfg.setString("restart-strategy.type","none");
                try(var env=StreamExecutionEnvironment.createLocalEnvironment(1,cfg);
                    var it=env.fromSource(src,WatermarkStrategy.noWatermarks(),"qa49").map(Mini49::show).executeAndCollect()){
                    var expected=new HashSet<>(List.of("0@0=49/orders/臺中","1@0=49/orders/上海",
                        "0@1=position","1@0=position","2@-1=position"));
                    for(int i=0;i<8;i++){
                        if(i==5){
                            put(producer,0,"成都"); put(producer,1,"深圳"); put(producer,2,"桃園");
                            expected.addAll(List.of("0@2=49/orders/成都","1@1=49/orders/深圳","2@0=49/orders/桃園"));
                        }
                        String row=it.next();
                        System.out.println("MiniCluster output "+row);
                        if(!expected.remove(row)) throw new AssertionError(row);
                    }
                    if(!expected.isEmpty()||requests.get()<2) throw new AssertionError();
                }
                System.out.println("WorkloadKafkaSource replay + live OK topic="+topic+" HTTPS bootstrap="+requests.get());
            } finally {server.stop(0);}
        }
    }
}
