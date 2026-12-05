package org.jivesoftware.util;

import java.time.Instant;

/**
 * OF-3504 diagnostics only: never merged. Prints a timestamped line with the current thread to standard out.
 */
public final class Diag
{
    private Diag() {}

    public static void print(final String message)
    {
        System.out.println("DIAG " + Instant.now() + " [" + Thread.currentThread().getName() + "] " + message);
    }

    public static String chain(Throwable t)
    {
        final StringBuilder sb = new StringBuilder();
        int depth = 0;
        while (t != null && depth++ < 8) {
            if (sb.length() > 0) {
                sb.append(" <- caused by ");
            }
            sb.append(t.getClass().getName()).append(": ").append(t.getMessage());
            t = t.getCause();
        }
        return sb.toString();
    }
}
