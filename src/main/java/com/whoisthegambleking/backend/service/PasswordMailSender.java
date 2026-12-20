package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PasswordRecoveryProperties;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import java.time.Instant;

@Component
public class PasswordMailSender {
    private final ObjectProvider<JavaMailSender> senders;
    private final PasswordRecoveryProperties properties;

    public PasswordMailSender(ObjectProvider<JavaMailSender> senders, PasswordRecoveryProperties properties) {
        this.senders = senders;
        this.properties = properties;
    }

    public void send(String recipient, String resetLink) {
        sendMessage(recipient, "Reset your password",
                "Use this single-use link to reset your password. It expires shortly.\n" + resetLink
                + "\nIf you did not request this, ignore this email.");
    }

    public void sendSignupCode(String recipient, String otp, Instant expiresAt) {
        if (otp == null || !otp.matches("[0-9]{6}") || expiresAt == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        sendMessage(recipient, "Verify your email",
                "Your Gambleking verification code: " + otp + "\nExpires at (UTC): " + expiresAt
                + "\nIf you did not request this, ignore this email.");
    }

    private void sendMessage(String recipient, String subject, String text) {
        var sender = senders.getIfAvailable();
        if (sender == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        var message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(recipient);
        message.setSubject(subject);
        message.setText(text);
        sender.send(message);
    }
}
