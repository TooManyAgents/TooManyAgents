/*
 * This file is part of BlueMap, licensed under the MIT License (MIT).
 *
 * Copyright (c) Blue (Lukas Rieger) <https://bluecolored.de>
 * Copyright (c) contributors
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package toomanyagents.bluemap.logger;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** BlueMap's log calls, sent to Minecraft's log. No-flood messages are logged once per key. */
public final class Logger {
    public static final Logger global = new Logger();
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    public void logError(String message, Throwable throwable) { LOG.error(message, throwable); }
    public void logWarning(String message) { LOG.warn(message); }
    public void logInfo(String message) { LOG.info(message); }
    public void logDebug(String message) { LOG.debug(message); }
    public void noFloodWarning(String key, String message) { if (logged.add(key)) LOG.warn(message); }
    public void noFloodWarning(String message) { noFloodWarning(message, message); }
    public void noFloodDebug(String key, String message) { if (logged.add(key)) LOG.debug(message); }
    public void noFloodDebug(String message) { noFloodDebug(message, message); }
}
