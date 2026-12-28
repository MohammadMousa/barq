package com.barq.auth.telegram;

import com.barq.auth.otp.OtpChannel;
import org.springframework.stereotype.Component;

import java.util.Map;

// Delivers a code as a message from the bot to the person's own chat.
@Component
public class TelegramOtpChannel implements OtpChannel {

    private final TelegramClient telegram;

    public TelegramOtpChannel(TelegramClient telegram) {
        this.telegram = telegram;
    }

    @Override
    public String key() {
        return "telegram";
    }

    @Override
    public boolean available() {
        return telegram.enabled();
    }

    @Override
    public void send(String recipient, String code, String language) {
        String text = "ar".equals(language)
            ? "رمزك لـ برق: " + code + "\nأدخل هذا الرمز فقط إذا كنت أنت من بدأ تسجيل الدخول. لا تشاركه مع أحد. إن لم تكن أنت، تجاهل هذه الرسالة."
            : "Your code for Barq: " + code + "\nEnter this code only if you started this sign-in. Don't share it with anyone. If you didn't, ignore this.";
        try {
            telegram.send(Long.parseLong(recipient), text, Map.of("remove_keyboard", true));
        } catch (TelegramClient.TelegramException e) {
            throw new DeliveryFailed(e.getMessage(), e.chatGone());
        }
    }
}
