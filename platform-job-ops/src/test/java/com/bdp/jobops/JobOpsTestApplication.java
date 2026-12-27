package com.bdp.jobops;
import com.bdp.common.api.ApiResponse;
import com.bdp.common.exception.BdpException;
import com.bdp.jobops.submitter.SessionRestFlinkJobSubmitter;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import javax.sql.DataSource;
import java.nio.file.*;
import java.util.UUID;
@SpringBootConfiguration @EnableAutoConfiguration
@ComponentScan(basePackages={"com.bdp.cluster","com.bdp.jobops"},excludeFilters={
    @ComponentScan.Filter(type=FilterType.ANNOTATION,classes=TestConfiguration.class),
    @ComponentScan.Filter(type=FilterType.ASSIGNABLE_TYPE,classes=SessionRestFlinkJobSubmitter.class)})
@EntityScan(basePackages={"com.bdp.cluster.entity","com.bdp.jobops.entity"})
@EnableJpaRepositories(basePackages={"com.bdp.cluster.repository","com.bdp.jobops.repository"})
public class JobOpsTestApplication {
    @Bean DataSource dataSource() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:ops_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        ds.setDriverClassName("org.h2.Driver");
        Path dir=Path.of("../platform-server/src/main/resources/db/migration");
        if(!Files.isDirectory(dir)) dir=Path.of("platform-server/src/main/resources/db/migration");
        var p=new ResourceDatabasePopulator();p.setSqlScriptEncoding("UTF-8");
        for(String s:new String[]{"V1__init_bdp_schema.sql","V2__ai_dialogue_and_feature_knowledge.sql","V3__environments_clusters_security_rbac.sql","V4__ai_turn_provider_attribution.sql"}) p.addScript(new FileSystemResource(dir.resolve(s)));
        p.execute(ds);return ds;
    }
    @RestControllerAdvice static class Errors {
        @ExceptionHandler(BdpException.class) ResponseEntity<?> handle(BdpException e) {return ResponseEntity.status(e.getHttpStatus()).body(ApiResponse.fail(e.getErrorCode(),e.getMessage(),null));}
    }
}
