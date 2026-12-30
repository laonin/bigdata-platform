import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.explorer.cluster.*;
import com.bdp.explorer.kafka.*;
import com.bdp.explorer.kafka.KafkaExplorerDtos.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.time.Duration;
import static com.bdp.explorer.cluster.ExplorerClusterRegistry.ID;

public class Explorer49 {
    static final String suffix=UUID.randomUUID().toString().substring(0,8);
    static final String topic="qa49-orders-"+suffix, group="qa49-reader-"+suffix;
    static final long origin=System.currentTimeMillis()-60000;
    static KafkaExplorerService svc;
    static int checks;
    static void ok(boolean yes,String why) { if(!yes) throw new AssertionError(why); checks++; }
    static byte[] bytes(String s) {return s==null?null:s.getBytes(StandardCharsets.UTF_8);}
    static List<String> ids(MessageBrowseResponse page) {
        return page.messages().stream().map(x->x.partition()+"@"+x.offset()).toList();
    }
    static MessageBrowseResponse view(int part,String mode,Long pos,int size,String word) {
        var page=svc.browseMessages(ID,topic,part,mode,"OFFSET".equals(mode)?pos:null,
                       "TIMESTAMP".equals(mode)?pos:null,size,word);
        System.out.printf("P%d %s %s limit=%d filter=%s => %s scan=%d truncated=%s%n",
            part,mode,pos,size,word,ids(page),page.scannedCount(),page.truncated());
        return page;
    }
    static void seed(ExplorerClientCache cache,ExplorerClusterRegistry registry) throws Exception {
        svc.createTopic(ID,new CreateTopicRequest(topic,3,(short)1,Map.of()));
        ok(view(-1,"EARLIEST",null,10,"").messages().isEmpty(),"empty topic");
        var target=registry.resolveKafka(49L,ID);
        try(var lease=cache.acquireKafkaProducerLease(target)){
            String[] vals={"{\"城市\":\"臺北\"}","上海 付款","正常出貨",null,"退款","完成"};
            for(int i=0;i<9;i++){
                int p=(i<6?0:1),n=i<6?i:i-6;
                String val=p==0?vals[n]:"訂單-"+n;
                byte[] raw=p==1 && n==2?new byte[]{(byte)0xff,0x00}:bytes(val);
                var rec=new ProducerRecord<byte[],byte[]>(topic,p,origin+(2*n+p)*1000,
                       bytes(n==0?null:"鍵-"+p+"-"+n),raw);
                if(p==0&&n==2) {
                    rec.headers().add("region",bytes("華東"));
                    rec.headers().add("region",bytes("華北"));
                    rec.headers().add("note",null);
                    rec.headers().add("note",bytes(""));
                }
                var result=lease.client().send(rec).get();
                ok(result.partition()==p && result.offset()==n,"seed");
            }
        }
        var last=svc.produceMessage(ID,topic,new ProduceMessageRequest("","",1,Map.of("Trace","TaIPEI")));
        ok(last.offset()==3 && last.partition()==1,"product producer");
        try(var cfg=cache.openKafkaConsumerConfig(target)){
            cfg.properties().put("group.id",group);
            cfg.properties().put("client.id","qa49-checkpoint");
            try(var reader=new KafkaConsumer<byte[],byte[]>(cfg.properties())) {
                var a=new TopicPartition(topic,0);
                var b=new TopicPartition(topic,1);
                reader.assign(List.of(a,b));
                reader.seek(a,0); reader.seek(b,0);
                var read=reader.poll(Duration.ofSeconds(4));
                ok(read.count()>0,"synthetic reader");
                reader.commitSync(Map.of(a,new OffsetAndMetadata(2),b,new OffsetAndMetadata(1)));
            }
        }
    }
    static ConsumerGroupDetail positions() {
        var d=svc.getConsumerGroupDetail(ID,group);
        System.out.println("group "+group+" "+d.offsets()+" lag="+d.totalLag());
        ok(d.totalLag()==7 && d.offsets().equals(List.of(
                new ConsumerGroupOffsetDto(topic,0,2L,6,4),
                new ConsumerGroupOffsetDto(topic,1,1L,4,3))),"group position");
        ok(svc.listConsumerGroups(ID).stream().anyMatch(x->x.groupId().equals(group)&&x.totalLag()==7),"lag summary");
        return d;
    }
    static void browse() {
        var detail=svc.getTopicDetail(ID,topic);
        System.out.println(detail.partitions());
        ok(detail.partitionCount()==3 && detail.messageCount()==10 && detail.consumerGroups().get(0).totalLag()==7,"detail");
        ok(detail.partitions().stream().map(PartitionInfo::latestOffset).toList().equals(List.of(6L,4L,0L)),"partition ends");
        ok(svc.listTopics(ID,false).equals(List.of(new TopicSummary(topic,3,1,10,false))),"list");
        var before=positions();
        var all=view(-1,"EARLIEST",null,20,"");
        ok(ids(all).equals(List.of("0@0","1@0","0@1","1@1","0@2","1@2","0@3","0@4","0@5","1@3")),"complete ordering");
        var rows=all.messages();
        ok(rows.get(0).value().format().equals("JSON") && rows.get(0).value().text().contains("臺北"),"UTF-8 JSON");
        ok(rows.get(6).value().format().equals("NULL") && rows.get(6).value().text()==null,"tombstone");
        ok(rows.get(9).value().format().equals("TEXT") && rows.get(9).value().text().equals(""),"empty text");
        ok(rows.get(5).value().format().equals("BINARY") && rows.get(5).value().text().equals("/wA="),"binary");
        System.out.println("formats "+rows.stream().map(r->r.value().format()).toList());
        ok(view(2,"LATEST",null,10,"").messages().isEmpty(),"empty partition");
        var page1=view(0,"EARLIEST",null,3,"");
        var page2=view(0,"OFFSET",3L,3,"");
        var page3=view(0,"OFFSET",6L,3,"");
        ok(ids(page1).equals(List.of("0@0","0@1","0@2"))&&ids(page2).equals(List.of("0@3","0@4","0@5"))
            &&page3.messages().isEmpty(),"partition pagination");
        System.out.println("exact final page truncated="+page2.truncated()+" next page size="+page3.messages().size());
        ok(!page2.truncated() && page1.truncated() && !page3.truncated(),"exact last page");
        ok(ids(view(-1,"LATEST",null,2,"")).equals(List.of("1@3","0@5")),"latest");
        ok(ids(view(0,"TIMESTAMP",origin+4000,20,"")).equals(List.of("0@2","0@3","0@4","0@5")),"inclusive timestamp");
        ok(view(-1,"TIMESTAMP",System.currentTimeMillis()+10000,10,"").messages().isEmpty(),"future");
        ok(ids(view(-1,"EARLIEST",null,20,"臺北")).equals(List.of("0@0")),"value filter");
        ok(ids(view(-1,"EARLIEST",null,20,"鍵-1-1")).equals(List.of("1@1")),"key filter");
        ok(ids(view(-1,"EARLIEST",null,20," taipei ")).equals(List.of("1@3")),"header value");
        ok(ids(view(-1,"EARLIEST",null,20,"TRACE")).equals(List.of("1@3")),"header key");
        ok(view(-1,"EARLIEST",null,20,"不存在").messages().isEmpty(),"no match");
        System.out.println("repeat headers input=[華東,華北] displayed="+rows.get(4).headers());
        var msg=rows.get(4);
        ok(msg.headers().equals(Map.of("region","華北","note","")),"legacy headers");
        ok(msg.headerEntries().equals(List.of(new KafkaHeaderEntry("region","華東"),new KafkaHeaderEntry("region","華北"),
                new KafkaHeaderEntry("note",null),new KafkaHeaderEntry("note",""))),"ordered headers");
        System.out.println("wire "+new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(msg).get("headerEntries"));
        ok(ids(view(0,"EARLIEST",null,20,"華東")).equals(List.of("0@2")),"first repeated value");
        ok(ids(view(0,"EARLIEST",null,20,"華北")).equals(List.of("0@2")),"second repeated value");
        var truth=ids(all).subList(0,2);
        for(int i=0;i<3;i++){
            var small=ids(view(-1,"EARLIEST",null,2,""));
            System.out.println("bounded earliest expected="+truth+" actual="+small+" match="+small.equals(truth));
            ok(small.equals(truth),"interleaved earliest");
        }
        ok(ids(view(-1,"EARLIEST",null,2,"鍵")).equals(List.of("0@1","1@1")),"keyword ordering");
        ok(positions().offsets().equals(before.offsets()),"browse never commits");
    }
    // A small real broker corpus at the scan boundary, with non-monotone CreateTime.
    static void boundary(ExplorerClientCache cache,ExplorerClusterRegistry registry) throws Exception {
        String name="qa49-boundary-"+suffix;
        svc.createTopic(ID,new CreateTopicRequest(name,3,(short)1,Map.of()));
        // Topic creation can return before the new replicas serve fetches. Wait before
        // producing any fixture, and never replay a partially sent batch.
        long until=System.nanoTime()+15_000_000_000L;
        while(true) {
            try {
                if(svc.getTopicDetail(ID,name).partitions().stream().allMatch(p->p.leader()==1 && p.isr().contains(1))
                     && svc.browseMessages(ID,name,-1,"EARLIEST",null,null,1,"").messages().isEmpty()) break;
            } catch(com.bdp.common.exception.BdpException notReady) {
                if(System.nanoTime()>until) throw notReady;
            }
            if(System.nanoTime()>until) throw new AssertionError("fixture topic unavailable");
            Thread.sleep(200);
        }
        try(var lease=cache.acquireKafkaProducerLease(registry.resolveKafka(49L,ID))) {
            var producer=lease.client();
            var sends=new ArrayList<java.util.concurrent.Future<org.apache.kafka.clients.producer.RecordMetadata>>();
            for(int i=0;i<4999;i++) {
                long ts=origin+(i==0 || i==4998?10000:2000);
                sends.add(producer.send(new ProducerRecord<>(name,0,ts,null,bytes(i==4998?"邊界":"日常"))));
            }
            sends.add(producer.send(new ProducerRecord<>(name,1,origin+10000,null,bytes("同時"))));
            producer.flush();
            for(var future:sends) future.get();
            var last=svc.browseMessages(ID,name,-1,"EARLIEST",null,null,1,"邊界");
            System.out.println("cap5000 "+ids(last)+" scan="+last.scannedCount()+" truncated="+last.truncated());
            ok(ids(last).equals(List.of("0@4998")) && last.scannedCount()==5000 && !last.truncated(),"exact cap");
            var time=svc.browseMessages(ID,name,-1,"TIMESTAMP",null,origin+10000,3,"");
            System.out.println("timestamp + tie "+ids(time)+" scan="+time.scannedCount()+" truncated="+time.truncated());
            ok(ids(time).equals(List.of("0@0","1@0","0@4998")) && !time.truncated(),"timestamp ties and regressions");
            producer.send(new ProducerRecord<>(name,0,origin+20000,null,bytes("新增"))).get();
            var head=svc.browseMessages(ID,name,-1,"EARLIEST",null,null,2,"新增");
            var tail=svc.browseMessages(ID,name,-1,"LATEST",null,null,2,"新增");
            System.out.println("cap5001 head "+ids(head)+" scan="+head.scannedCount()+" truncated="+head.truncated());
            System.out.println("cap5001 tail "+ids(tail)+" scan="+tail.scannedCount()+" truncated="+tail.truncated());
            ok(head.messages().isEmpty() && head.scannedCount()==5000 && head.truncated(),"head cap");
            ok(ids(tail).equals(List.of("0@4999")) && tail.scannedCount()==5000 && tail.truncated(),"tail cap skew");
            var recent=svc.browseMessages(ID,name,-1,"LATEST",null,null,3,"");
            System.out.println("skewed latest "+ids(recent)+" scan="+recent.scannedCount());
            ok(ids(recent).equals(List.of("0@4999","0@4998","1@0")) && recent.scannedCount()==4,"skew and ties");
        }
    }
    public static void main(String[] args) throws Exception {
        ok("1".equals(System.getenv("LAB_K49")) && Files.isRegularFile(Path.of("keys/ca.crt")),"lab only");
        var registry=new ExplorerClusterRegistry();
        try (var km=new KeytabMaterializer(Path.of("tmp").toAbsolutePath())){
            var cache=new ExplorerClientCache(km,new HBaseConfigurationFactory());
            try {
                svc=new KafkaExplorerService(registry,cache,new MaintenanceGateService());
                var info=svc.overview(ID);
                ok(args[0].equals(info.kafkaClusterId()) && info.brokerCount()==1 && info.topicCount()==0,"fresh cluster");
                System.out.println("Explorer verified cluster "+info.kafkaClusterId()+" client="+
                    org.apache.kafka.common.utils.AppInfoParser.getVersion()+" topic="+topic+" origin="+origin);
                seed(cache,registry);
                browse();
                if ("r51".equals(System.getenv("MODE"))) boundary(cache,registry);
                System.out.println("Explorer assertions="+checks+"");
            } finally {cache.closeAll();}
        }
    }
}
