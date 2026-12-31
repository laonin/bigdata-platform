package com.bdp.offline;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Run only under the disposable, CA-verified launcher in docs/ux-review/r145. */
@EnabledIfEnvironmentVariable(named="R145_DIR", matches=".+")
class Upgrade145MysqlIT extends Upgrade145Test {
    private static final AtomicInteger NEXT = new AtomicInteger();

    @Override DriverManagerDataSource database() throws Exception {
        Path root = Path.of("..","target").toRealPath();
        Path dir = Path.of(System.getenv("R145_DIR")).toRealPath();
        assertEquals(root,dir.getParent());
        assertTrue(dir.getFileName().toString().startsWith("qa145-"));
        long pid = Long.parseLong(System.getenv("R145_PID"));
        assertEquals(pid,Long.parseLong(Files.readString(dir.resolve("db.pid")).trim()));
        assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        int port = Integer.parseInt(System.getenv("R145_PORT"));
        assertTrue(port>=20000 && port<=65535);
        String schema="qa145x"+NEXT.getAndIncrement();
        var source = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+port+"/"+schema+
                "?sslMode=VERIFY_CA&trustCertificateKeyStoreType=PKCS12&fallbackToSystemTrustStore=false"+
                "&trustCertificateKeyStoreUrl="+dir.resolve("trust.p12").toUri()+
                "&trustCertificateKeyStorePassword=publicca&connectTimeout=3000&socketTimeout=15000",
                "qa145",System.getenv("R145_PASSWORD"));
        var identity=new JdbcTemplate(source).queryForMap(
                "select @@port p,@@datadir d,database() db,current_user() u,version() v");
        assertEquals(port,((Number)identity.get("p")).intValue());
        assertEquals(dir.resolve("data").toRealPath(),Path.of((String)identity.get("d")).toRealPath());
        assertEquals(schema,identity.get("db"));
        assertEquals("qa145@127.0.0.1",identity.get("u"));
        assertTrue(identity.get("v").toString().startsWith("9.7.1"));
        return source;
    }
}
