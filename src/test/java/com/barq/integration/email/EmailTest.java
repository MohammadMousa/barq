package com.barq.integration.email;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

class EmailTest {

    static class Recording implements EmailProvider {
        final List<Message> sent = new CopyOnWriteArrayList<>();
        final CountDownLatch one = new CountDownLatch(1);
        boolean fail;

        public String key() { return "recording"; }
        public boolean available() { return true; }
        public void send(Message m) {
            if (fail) throw new DeliveryFailed("down", null);
            sent.add(m);
            one.countDown();
        }
    }

    @Test
    void aTemplateIsFilledInTheRecipientsLanguage() throws Exception {
        var provider = new Recording();
        var service = new EmailService(List.of(provider), "recording", "", "en");
        assertTrue(service.send("a@example.com", EmailTemplate.REFUND_NEEDS_ATTENTION, "ar",
            Map.of("refundId", 7, "paymentId", 3, "amount", "12.50", "currency", "SAR")));
        assertTrue(provider.one.await(5, TimeUnit.SECONDS));
        var m = provider.sent.get(0);
        assertEquals("برق: استرداد يحتاج إلى انتباهك", m.subject());
        assertTrue(m.text().contains("الاسترداد 7") && m.text().contains("12.50 SAR"), m.text());
        assertFalse(m.text().contains("{"), "every placeholder is filled");
    }

    @Test
    void nothingIsSentAndNothingBreaksWhenEmailIsNotSetUpOrFails() throws Exception {
        var none = new EmailService(List.of(), "smtp", "x@example.com", "en");
        assertFalse(none.enabled());
        assertFalse(none.send("a@example.com", EmailTemplate.TEST, "en", Map.of()));
        none.toAdmins(EmailTemplate.TEST, Map.of());   // no error

        var broken = new Recording();
        broken.fail = true;
        var service = new EmailService(List.of(broken), "recording", "ops@example.com, second@example.com", "en");
        assertTrue(service.send("a@example.com", EmailTemplate.TEST, "en", Map.of()), "queued; the failure stays in the background");
        service.toAdmins(EmailTemplate.TEST, Map.of());
        Thread.sleep(200);
        assertTrue(broken.sent.isEmpty());
    }

    // A minimal SMTP server that records the message it is given.
    @Test
    void theSmtpAdapterDeliversToARealSmtpServer() throws Exception {
        List<String> received = new ArrayList<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    var in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    var out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
                    out.print("220 test\r\n"); out.flush();
                    boolean data = false;
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (data) {
                            if (line.equals(".")) { data = false; out.print("250 ok\r\n"); out.flush(); }
                            else received.add(line);
                            continue;
                        }
                        String c = line.toUpperCase();
                        if (c.startsWith("EHLO") || c.startsWith("HELO")) out.print("250 hello\r\n");
                        else if (c.startsWith("DATA")) { data = true; out.print("354 go\r\n"); }
                        else if (c.startsWith("QUIT")) { out.print("221 bye\r\n"); out.flush(); break; }
                        else out.print("250 ok\r\n");
                        out.flush();
                    }
                } catch (IOException ignored) { }
            });
            t.start();
            var sender = new JavaMailSenderImpl();
            sender.setHost("localhost");
            sender.setPort(server.getLocalPort());
            var provider = new SmtpEmailProvider(new ObjectProvider<JavaMailSender>() {
                public JavaMailSender getObject() { return sender; }
                public JavaMailSender getObject(Object... args) { return sender; }
                public JavaMailSender getIfAvailable() { return sender; }
                public JavaMailSender getIfUnique() { return sender; }
            }, "Barq <noreply@example.com>");
            assertTrue(provider.available());
            provider.send(new EmailProvider.Message("driver@example.com", "Hello", "Body text"));
            t.join(5000);
        }
        String all = String.join("\n", received);
        assertTrue(all.contains("Body text"), all);
        assertTrue(all.contains("Subject: Hello"), all);
    }

    @Test
    void withoutAHostTheSmtpAdapterIsNotAvailable() {
        var provider = new SmtpEmailProvider(new ObjectProvider<JavaMailSender>() {
            public JavaMailSender getObject() { throw new IllegalStateException(); }
            public JavaMailSender getObject(Object... args) { throw new IllegalStateException(); }
            public JavaMailSender getIfAvailable() { return null; }
            public JavaMailSender getIfUnique() { return null; }
        }, "noreply@example.com");
        assertFalse(provider.available());
    }
}
