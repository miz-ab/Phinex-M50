package com.phinix.middleware.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("middleware.audit")
public record MessageAuditProperties(boolean enabled) {}
