package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.PasswordMailDelivery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "app.password-recovery.delivery-enabled", havingValue = "true")
public class PasswordMailScheduling {
    private static final Logger log = LoggerFactory.getLogger(PasswordMailScheduling.class);
    private final PasswordMailDelivery delivery;

    public PasswordMailScheduling(PasswordMailDelivery delivery, Environment environment) {
        if (environment.getProperty("spring.mail.host", "").isBlank()) {
            throw new IllegalStateException("SMTP_HOST is required when reset mail delivery is enabled");
        }
        this.delivery = delivery;
    }

    @Scheduled(fixedDelayString = "${app.password-recovery.poll-interval:30000}")
    public void dispatch() {
        try { delivery.deliverPending(); }
        catch (RuntimeException exception) { log.warn("Password reset mail queue temporarily unavailable"); }
    }
}
