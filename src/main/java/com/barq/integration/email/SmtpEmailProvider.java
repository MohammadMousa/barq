package com.barq.integration.email;

import com.barq.integration.Integrations;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

// Plain SMTP, set up with BARQ_SMTP_* (see application.yml). In development, Mailpit catches the mail without sending it.
@Component
public class SmtpEmailProvider implements EmailProvider {

    private final JavaMailSender sender;
    private final String from;

    public SmtpEmailProvider(ObjectProvider<JavaMailSender> sender, @Value("${barq.email.from:}") String from) {
        this.sender = sender.getIfAvailable();   // absent when no host is configured
        this.from = from.trim();
    }

    @Override
    public String key() {
        return "smtp";
    }

    @Override
    public boolean available() {
        return sender != null && !from.isEmpty();
    }

    @Override
    public void send(Message message) {
        var mail = new SimpleMailMessage();
        mail.setFrom(from);
        mail.setTo(message.to());
        mail.setSubject(message.subject());
        mail.setText(message.text());
        try {
            // Sending twice would be two emails, so one attempt only.
            Integrations.call("smtp", "send", 1, () -> {
                sender.send(mail);
                return null;
            });
        } catch (Integrations.CallFailed e) {
            throw new DeliveryFailed(e.getMessage(), e);
        }
    }
}
