package com.bdp.cluster.context;

import com.bdp.common.exception.BdpException;

/**
 * Thread-local holder for the active {@link EnvironmentContext} during HTTP request handling.
 */
public final class EnvironmentContextHolder {

    private static final ThreadLocal<EnvironmentContext> CONTEXT = new ThreadLocal<>();

    private EnvironmentContextHolder() {
    }

    public static void set(EnvironmentContext context) {
        if (context == null) {
            CONTEXT.remove();
        } else {
            CONTEXT.set(context);
        }
    }

    public static EnvironmentContext get() {
        return CONTEXT.get();
    }

    public static EnvironmentContext require() {
        EnvironmentContext ctx = CONTEXT.get();
        if (ctx == null) {
            throw new BdpException(
                    "MISSING_ENV_CONTEXT",
                    "No EnvironmentContext bound to current request thread",
                    400
            );
        }
        return ctx;
    }

    public static void clear() {
        CONTEXT.remove();
    }
}
