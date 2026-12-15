package com.barq.notify;

// Delivers a message to a user's phone. Telegram today; a push service such as FCM can be added beside it.
public interface PushProvider {

    enum Result { SENT, UNREACHABLE, RETRY }

    boolean available();

    Result send(long userId, String text);
}
