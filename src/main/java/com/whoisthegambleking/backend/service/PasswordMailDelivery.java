package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PasswordRecoveryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PasswordMailDelivery {
    private static final Logger log = LoggerFactory.getLogger(PasswordMailDelivery.class);
    private final PasswordRecoveryService recovery;
    private final ResetMailCipher cipher;
    private final PasswordMailSender sender;
    private final PasswordRecoveryProperties properties;

    public PasswordMailDelivery(PasswordRecoveryService recovery, ResetMailCipher cipher,
                                PasswordMailSender sender, PasswordRecoveryProperties properties) {
        this.recovery = recovery;
        this.cipher = cipher;
        this.sender = sender;
        this.properties = properties;
    }

    // No outer transaction: the claim/lease commits before SMTP; acknowledgement is separate.
    public void deliverPending() {
        for (var id : recovery.pendingMail()) {
            try {
                var attempt = recovery.claimMail(id);
                if (attempt.isEmpty()) continue;
                var mail = attempt.get();
                var credential = cipher.reveal(mail.encryptedCredential(), mail.tokenId());
                sender.send(mail.recipient(), properties.resetUrl() + "?token=" + credential);
                recovery.mailDelivered(id, mail.attempt());
            } catch (RuntimeException exception) {
                // Never log SMTP errors/causes, recipients, credentials, or reset links.
                log.warn("Password reset mail delivery deferred");
            }
        }
    }
}
