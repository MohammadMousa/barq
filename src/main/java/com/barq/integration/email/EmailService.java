package com.barq.integration.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// The way the rest of Barq sends email: a template, a language, values. It picks the configured provider, sends in the
// background and never throws: a mail problem must not break the payment, trip or approval that triggered it.
@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    private final List<EmailProvider> providers;
    private final String providerKey;
    private final List<String> adminTo;
    private final String adminLanguage;
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "email");
        t.setDaemon(true);
        return t;
    });

    public EmailService(List<EmailProvider> providers, @Value("${barq.email.provider:smtp}") String providerKey,
                        @Value("${barq.email.admin-to:}") String adminTo, @Value("${barq.email.admin-language:en}") String adminLanguage) {
        this.providers = providers;
        this.providerKey = providerKey.trim();
        this.adminTo = Arrays.stream(adminTo.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        this.adminLanguage = "ar".equals(adminLanguage.trim()) ? "ar" : "en";
    }

    private EmailProvider provider() {
        return providers.stream().filter(p -> p.key().equals(providerKey)).findFirst().orElse(null);
    }

    public boolean enabled() {
        EmailProvider p = provider();
        return p != null && p.available();
    }

    public String providerKey() {
        return providerKey;
    }

    // Queues one email. Returns false when email is not set up (nothing is sent).
    public boolean send(String to, EmailTemplate template, String language, Map<String, ?> values) {
        EmailProvider p = provider();
        if (p == null || !p.available() || to == null || to.isBlank()) return false;
        String lang = "ar".equals(language) ? "ar" : "en";
        var message = new EmailProvider.Message(to.trim(), template.subject(lang), fill(template.body(lang), values));
        background.execute(() -> {
            try {
                p.send(message);
            } catch (RuntimeException e) {
                // The address, subject and text stay out of the log.
                log.warn("Email {} could not be sent: {}", template, e.getClass().getSimpleName());
            }
        });
        return true;
    }

    // To the administrators' address list (`barq.email.admin-to`).
    public void toAdmins(EmailTemplate template, Map<String, ?> values) {
        for (String to : adminTo) send(to, template, adminLanguage, values);
    }

    static String fill(String text, Map<String, ?> values) {
        String out = text;
        if (values != null) for (var e : values.entrySet()) out = out.replace("{" + e.getKey() + "}", String.valueOf(e.getValue()));
        return out;
    }
}
