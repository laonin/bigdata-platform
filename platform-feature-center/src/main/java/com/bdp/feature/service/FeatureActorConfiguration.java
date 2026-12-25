package com.bdp.feature.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class FeatureActorConfiguration {
    @Bean
    @ConditionalOnMissingBean(FeatureActorContext.class)
    public FeatureActorContext featureActorContext(@Value("${bdp.security.enabled:false}") boolean securityEnabled) {
        return new FeatureActorContext() {
            public String currentUsername() { return securityEnabled ? "anonymous" : "local"; }
            public String currentRole() { return securityEnabled ? "VIEWER" : "ADMIN"; }
            public Long currentUserId() { return null; }
        };
    }
}
