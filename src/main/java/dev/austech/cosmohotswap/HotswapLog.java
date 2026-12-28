/*
 * Copyright (C) 2026 AusTech Development
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package dev.austech.cosmohotswap;

import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Lightweight logger that bridges to HotswapAgent's {@code AgentLogger} when running under
 * HotswapAgent, and falls back to {@link java.util.logging.Logger} in standalone {@code -javaagent} mode.
 */
public final class HotswapLog {

    private static final Logger JUL = Logger.getLogger("CosmoHotswap");
    private static final Object AGENT_LOGGER;
    private static final Method AGENT_INFO;
    private static final Method AGENT_WARNING;
    private static final Method AGENT_WARNING_THROWABLE;
    private static final Method AGENT_DEBUG;

    static {
        Object logger = null;
        Method info = null;
        Method warn = null;
        Method warnEx = null;
        Method debug = null;
        try {
            Class<?> agentLoggerClass = Class.forName("org.hotswap.agent.logging.AgentLogger");
            Method getLogger = agentLoggerClass.getMethod("getLogger", Class.class);
            logger = getLogger.invoke(null, HotswapLog.class);
            info = agentLoggerClass.getMethod("info", String.class, Object[].class);
            warn = agentLoggerClass.getMethod("warning", String.class, Object[].class);
            warnEx = agentLoggerClass.getMethod("warning", String.class, Throwable.class, Object[].class);
            debug = agentLoggerClass.getMethod("debug", String.class, Object[].class);
        } catch (Throwable ignored) {
            // HotswapAgent not on classpath; JUL fallback will be used
        }
        AGENT_LOGGER = logger;
        AGENT_INFO = info;
        AGENT_WARNING = warn;
        AGENT_WARNING_THROWABLE = warnEx;
        AGENT_DEBUG = debug;
    }

    private static final Object[] EMPTY_ARGS = new Object[0];

    private HotswapLog() {
    }

    public static void info(String message) {
        if (AGENT_LOGGER != null && AGENT_INFO != null) {
            try {
                AGENT_INFO.invoke(AGENT_LOGGER, "[CosmoHS] " + message, EMPTY_ARGS);
                return;
            } catch (Throwable ignored) {
                // Fall through to JUL
            }
        }
        JUL.info("[CosmoHS] " + message);
    }

    public static void warning(String message) {
        if (AGENT_LOGGER != null && AGENT_WARNING != null) {
            try {
                AGENT_WARNING.invoke(AGENT_LOGGER, "[CosmoHS] " + message, EMPTY_ARGS);
                return;
            } catch (Throwable ignored) {
                // Fall through to JUL
            }
        }
        JUL.warning("[CosmoHS] " + message);
    }

    public static void warning(String message, Throwable error) {
        if (AGENT_LOGGER != null && AGENT_WARNING_THROWABLE != null) {
            try {
                AGENT_WARNING_THROWABLE.invoke(AGENT_LOGGER, "[CosmoHS] " + message, error, EMPTY_ARGS);
                return;
            } catch (Throwable ignored) {
                // Fall through to JUL
            }
        }
        JUL.log(Level.WARNING, "[CosmoHS] " + message, error);
    }

    public static void debug(String message) {
        if (AGENT_LOGGER != null && AGENT_DEBUG != null) {
            try {
                AGENT_DEBUG.invoke(AGENT_LOGGER, "[CosmoHS] " + message, EMPTY_ARGS);
                return;
            } catch (Throwable ignored) {
                // Fall through to JUL
            }
        }
        JUL.fine("[CosmoHS] " + message);
    }
}
