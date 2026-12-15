package com.barq.common;

import org.springframework.dao.ConcurrencyFailureException;

import java.util.function.Supplier;

public final class Deadlocks {

    private Deadlocks() {}

    // The database ends one side of a deadlock and rolls it back, so running that whole transaction again is safe.
    // Must be called from outside the transaction.
    public static <T> T retry(Supplier<T> transaction) {
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.get();
            } catch (ConcurrencyFailureException e) {
                if (attempt == 3) throw e;
            }
        }
    }
}
