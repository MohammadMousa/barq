package com.barq.auth.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.barq.auth.Role;
import com.barq.common.ApiException;
import com.barq.common.PhoneNumbers;
import com.barq.common.RateLimiter;
import com.barq.config.SettingsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

// Phone sign-in for customers and drivers through a Telegram bot (docs/authentication.md).
//
// The app starts a request and keeps its id to itself. The link it opens carries a different token. In Telegram the
// person shares their own phone number and the bot sends them a code, which must be typed back into the app that holds
// the request id. Sharing a number therefore signs nobody in: someone who sends their link to another person never sees
// that person's code unless it is read out to them.
//
// A chat that shared its number is remembered (telegram_links), so the next time the app can send the number to `start`
// and the code goes to that chat at once. A bot cannot write to someone who never opened it.
//
// Pending requests live in memory: they last minutes, one server polls the bot, and a restart just means starting again.
@Service
public class TelegramSignInService {

    private static final Logger log = LoggerFactory.getLogger(TelegramSignInService.class);

    static final Duration REQUEST_LIFE = Duration.ofMinutes(10);
    static final Duration CODE_LIFE = Duration.ofMinutes(5);
    static final int ATTEMPTS = 5;
    private static final int MAX_PENDING = 10_000;

    private final TelegramClient telegram;
    private final SettingsRepository settings;
    private final TelegramLinks links;
    private final SecureRandom random = new SecureRandom();

    // Limits, per hour unless said otherwise.
    private final RateLimiter perVisitor = new RateLimiter(10, Duration.ofMinutes(10));
    private final RateLimiter perPhone = new RateLimiter(5, Duration.ofHours(1));
    private final RateLimiter overall = new RateLimiter(300, Duration.ofHours(1));

    // For a staging system: numbers starting with the prefix sign in with a fixed code and no Telegram. Off when the prefix is empty.
    @Value("${barq.sign-in.fixed-code-prefix:}")
    private String fixedPrefix;
    @Value("${barq.sign-in.fixed-code:}")
    private String fixedCode;

    private final Map<String, Request> byId = new ConcurrentHashMap<>();
    private final Map<String, Request> byLink = new ConcurrentHashMap<>();
    private final Map<Long, Request> byChat = new ConcurrentHashMap<>();

    public TelegramSignInService(TelegramClient telegram, SettingsRepository settings, TelegramLinks links) {
        this.telegram = telegram;
        this.settings = settings;
        this.links = links;
    }

    private static final class Request {
        String id, link, language;
        Role role;
        Instant created, expires;
        String wantedPhone;   // what the app typed; proves nothing until a chat with that number gets the code
        Long chatId, telegramUser;
        String phone, firstName, lastName;
        byte[] codeHash;
        Instant codeExpires;
        int wrong;
        boolean used;
    }

    // What a correct code proves.
    public record Proven(Role role, String phone, String firstName, String lastName, String language) {}

    public record Started(String requestId, String botLink, long expiresInSeconds, boolean codeSent) {}

    // ── the app ──────────────────────────────────────────────────────────────

    public Started start(Role role, String language, String phone, String visitor) {
        String wanted = PhoneNumbers.normalize(phone, settings.activeCountry().callingCode());
        if (isFixedCodeNumber(wanted)) return startFixedCode(role, language, wanted);
        requireOn();
        purge();
        check(perVisitor, "v:" + visitor);
        check(overall, "all");
        if (byId.size() >= MAX_PENDING) throw ApiException.tooMany(60);
        String bot;
        try {
            bot = telegram.botName();
        } catch (TelegramClient.TelegramException e) {
            log.warn(e.getMessage());
            throw new ApiException(503, "TELEGRAM_UNAVAILABLE", "Telegram cannot be reached; try again later");
        }
        Request r = new Request();
        r.id = token(24);
        r.link = token(24);
        r.role = role;
        r.language = "ar".equalsIgnoreCase(language) ? "ar" : "en";
        r.created = Instant.now();
        r.expires = r.created.plus(REQUEST_LIFE);
        r.wantedPhone = wanted;
        boolean sent = wanted != null && sendToLinked(r);
        byId.put(r.id, r);
        byLink.put(r.link, r);
        return new Started(r.id, "https://t.me/" + bot + "?start=" + r.link, REQUEST_LIFE.toSeconds(), sent);
    }

    private boolean isFixedCodeNumber(String phone) {
        return !fixedPrefix.isBlank() && !fixedCode.isBlank() && phone != null && phone.startsWith(fixedPrefix);
    }

    // The code is already "sent": the app goes straight to asking for it.
    private Started startFixedCode(Role role, String language, String phone) {
        purge();
        Request r = new Request();
        r.id = token(24);
        r.link = token(24);
        r.role = role;
        r.language = "ar".equalsIgnoreCase(language) ? "ar" : "en";
        r.created = Instant.now();
        r.expires = r.created.plus(REQUEST_LIFE);
        r.wantedPhone = phone;
        r.phone = phone;
        r.codeHash = hash(r.id, fixedCode);
        r.codeExpires = r.expires;
        byId.put(r.id, r);
        byLink.put(r.link, r);
        return new Started(r.id, "https://telegram.org", REQUEST_LIFE.toSeconds(), true);
    }

    // Sends the code at once when the number has a linked chat. False: the customer has to open the bot.
    private boolean sendToLinked(Request r) {
        TelegramLinks.Link link = links.find(r.wantedPhone).orElse(null);
        if (link == null) return false;
        check(perPhone, r.wantedPhone);
        synchronized (r) {
            String code = newCode(r, r.wantedPhone, link.firstName(), link.lastName());
            try {
                sendCode(r, link.chatId(), code);
            } catch (TelegramClient.TelegramException e) {
                log.warn(e.getMessage());
                if (e.chatGone()) links.remove(r.wantedPhone);
                r.codeHash = null;
                return false;
            }
            r.telegramUser = link.telegramUser();
            r.chatId = link.chatId();
        }
        return true;
    }

    // Checks the code. A right one is accepted once; the fifth wrong one ends the request.
    public Proven verify(String requestId, String code) {
        Request r = requestId == null ? null : byId.get(requestId);
        if (!(r != null && isFixedCodeNumber(r.phone))) requireOn();
        if (r == null) throw gone();
        synchronized (r) {
            if (r.used || r.expires.isBefore(Instant.now())) throw gone();
            if (r.codeHash == null) throw new ApiException(409, "CODE_NOT_SENT", "Share your phone number with the bot first");
            if (r.codeExpires.isBefore(Instant.now())) {
                drop(r);
                throw new ApiException(410, "CODE_EXPIRED", "The code has expired; start again");
            }
            if (!MessageDigest.isEqual(r.codeHash, hash(r.id, code == null ? "" : code.trim()))) {
                r.wrong++;
                if (r.wrong >= ATTEMPTS) {
                    drop(r);
                    throw new ApiException(429, "TOO_MANY_ATTEMPTS", "Too many wrong codes; start again", Map.of("attemptsLeft", 0));
                }
                throw new ApiException(401, "CODE_WRONG", "That code is not right", Map.of("attemptsLeft", ATTEMPTS - r.wrong));
            }
            drop(r);
            return new Proven(r.role, r.phone, r.firstName, r.lastName, r.language);
        }
    }

    // ── the bot ──────────────────────────────────────────────────────────────

    // One message from Telegram. Only private chats with a person are answered.
    public void handle(JsonNode update) {
        JsonNode message = update.path("message");
        JsonNode from = message.path("from");
        if (message.isMissingNode() || !"private".equals(message.path("chat").path("type").asText()) || from.path("is_bot").asBoolean(false)) return;
        long chat = message.path("chat").path("id").asLong();
        long sender = from.path("id").asLong();
        String arabic = from.path("language_code").asText("").startsWith("ar") ? "ar" : "en";
        if (message.has("contact")) {
            contact(chat, sender, message.path("contact"), arabic);
            return;
        }
        String text = message.path("text").asText("").trim();
        if (text.startsWith("/start ")) started(chat, sender, text.substring(7).trim(), arabic);
        else say(chat, arabic, "Share your phone number to sign in with Telegram.", "شارك رقم هاتفك لتسجيل الدخول عبر تيليجرام.",
            shareButton(arabic));
    }

    private static Map<String, Object> shareButton(String language) {
        Map<String, Object> button = Map.of("text", "ar".equals(language) ? "مشاركة رقم هاتفي" : "Share my phone number", "request_contact", true);
        return Map.of("keyboard", List.of(List.of(button)), "one_time_keyboard", true, "resize_keyboard", true);
    }

    private void started(long chat, long sender, String link, String fallbackLanguage) {
        Request r = byLink.get(link);
        if (r == null || r.expires.isBefore(Instant.now())) {
            say(chat, fallbackLanguage, "This sign-in link has expired. Start again from the app.", "انتهت صلاحية رابط الدخول. ابدأ من التطبيق مرة أخرى.", null);
            return;
        }
        synchronized (r) {
            // The first person to open a link keeps it.
            if (r.used || (r.telegramUser != null && r.telegramUser != sender)) {
                say(chat, r.language, "This sign-in link cannot be used. Start again from the app.", "لا يمكن استخدام رابط الدخول هذا. ابدأ من التطبيق مرة أخرى.", null);
                return;
            }
            r.telegramUser = sender;
            r.chatId = chat;
        }
        byChat.put(chat, r);
        say(chat, r.language,
            "Sign in to Barq. Share your phone number to get a code. Continue only if you started this sign-in yourself.",
            "تسجيل الدخول إلى برق. شارك رقم هاتفك للحصول على رمز. تابع فقط إذا كنت أنت من بدأ تسجيل الدخول.",
            shareButton(r.language));
    }

    private void contact(long chat, long sender, JsonNode contact, String fallbackLanguage) {
        Request r = byChat.get(chat);
        if (r != null && (r.used || r.expires.isBefore(Instant.now()))) r = null;
        String language = r != null ? r.language : fallbackLanguage;
        // Only the sender's own number: a forwarded or typed contact of somebody else proves nothing.
        if (!contact.has("user_id") || contact.path("user_id").asLong() != sender) {
            say(chat, language, "Use the button to share your own phone number.", "استخدم الزر لمشاركة رقم هاتفك أنت.", shareButton(language));
            return;
        }
        // Telegram numbers are international, with or without the plus sign.
        String raw = contact.path("phone_number").asText("").trim();
        String phone;
        try {
            phone = PhoneNumbers.normalize(raw.startsWith("+") ? raw : "+" + raw, "");
        } catch (ApiException e) {
            phone = null;
        }
        if (phone == null) {
            say(chat, language, "This phone number cannot be used.", "لا يمكن استخدام رقم الهاتف هذا.", null);
            return;
        }
        String firstName = cut(contact.path("first_name").asText(null));
        String lastName = cut(contact.path("last_name").asText(null));
        links.save(phone, new TelegramLinks.Link(sender, chat, firstName, lastName));
        // Opened without the app's link: the newest sign-in the app started for this number, if one is waiting.
        if (r == null) r = waitingFor(phone);
        if (r == null) {
            say(chat, language, "Telegram is linked. Go back to the app and tap Send code.",
                "تم ربط تيليجرام. عد إلى التطبيق واضغط إرسال الرمز.", Map.of("remove_keyboard", true));
            return;
        }
        String code;
        synchronized (r) {
            if (r.used || (r.telegramUser != null && r.telegramUser != sender)) return;
            if (r.codeHash != null) {   // one code for a request: asking again would give more guesses
                say(chat, r.language, "A code was already sent. For a new one, start again from the app.",
                    "تم إرسال الرمز بالفعل. للحصول على رمز جديد ابدأ من التطبيق مرة أخرى.", null);
                return;
            }
            if (perPhone.acquire(phone) > 0) {
                say(chat, r.language, "Too many codes were asked for this number. Try again later.", "طُلبت رموز كثيرة لهذا الرقم. حاول لاحقا.", null);
                return;
            }
            r.telegramUser = sender;
            r.chatId = chat;
            code = newCode(r, phone, firstName, lastName);
        }
        sendCode(r, chat, code);
    }

    private Request waitingFor(String phone) {
        Instant now = Instant.now();
        return byId.values().stream()
            .filter(r -> phone.equals(r.wantedPhone) && r.codeHash == null && r.telegramUser == null && r.expires.isAfter(now))
            .max(Comparator.comparing(r -> r.created)).orElse(null);
    }

    private String newCode(Request r, String phone, String firstName, String lastName) {
        String code = String.format("%06d", random.nextInt(1_000_000));
        r.phone = phone;
        r.firstName = firstName;
        r.lastName = lastName;
        r.codeHash = hash(r.id, code);
        r.codeExpires = Instant.now().plus(CODE_LIFE);
        return code;
    }

    private void sendCode(Request r, long chat, String code) {
        say(chat, r.language,
            "Your code for Barq: " + code + "\nEnter this code only if you started this sign-in. Don't share it with anyone. If you didn't, ignore this.",
            "رمزك لـ برق: " + code + "\nأدخل هذا الرمز فقط إذا كنت أنت من بدأ تسجيل الدخول. لا تشاركه مع أحد. إن لم تكن أنت، تجاهل هذه الرسالة.",
            Map.of("remove_keyboard", true));
    }

    private void say(long chat, String language, String english, String arabic, Map<String, Object> markup) {
        telegram.send(chat, "ar".equals(language) ? arabic : english, markup);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void requireOn() {
        if (!telegram.enabled()) throw new ApiException(404, "TELEGRAM_OFF", "Telegram sign-in is not set up on this server");
    }

    private static ApiException gone() {
        return new ApiException(404, "REQUEST_NOT_FOUND", "This sign-in has expired or was already used; start again");
    }

    private static void check(RateLimiter limit, String key) {
        long wait = limit.acquire(key);
        if (wait > 0) throw ApiException.tooMany(wait);
    }

    private void drop(Request r) {
        r.used = true;
        byId.remove(r.id);
        byLink.remove(r.link);
        if (r.chatId != null) byChat.remove(r.chatId, r);
    }

    private void purge() {
        Instant now = Instant.now();
        for (Request r : byId.values()) {
            if (r.expires.isBefore(now)) drop(r);
        }
        perVisitor.purge();
        perPhone.purge();
        overall.purge();
    }

    // For tests: as after a restart.
    void forgetAll() {
        byId.clear();
        byLink.clear();
        byChat.clear();
        perVisitor.clear();
        perPhone.clear();
        overall.clear();
    }

    private static String cut(String s) {
        if (s == null || s.isBlank()) return null;
        String v = s.trim();
        return v.length() > 100 ? v.substring(0, 100) : v;
    }

    private String token(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] hash(String requestId, String code) {
        try {
            return MessageDigest.getInstance("SHA-256").digest((requestId + ":" + code).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
