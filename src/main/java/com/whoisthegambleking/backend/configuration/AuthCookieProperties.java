package com.whoisthegambleking.backend.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("app.auth.cookies")
public record AuthCookieProperties(@DefaultValue("true") boolean secure) {}
