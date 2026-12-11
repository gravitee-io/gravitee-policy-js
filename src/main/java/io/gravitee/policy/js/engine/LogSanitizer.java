/*
 * Copyright © 2015 The Gravitee team (http://gravitee.io)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.gravitee.policy.js.engine;

public final class LogSanitizer {

    private LogSanitizer() {}

    public static String sanitize(String message) {
        if (message == null) {
            return null;
        }
        var sanitized = new StringBuilder(message.length());
        for (char c : message.toCharArray()) {
            if (c == '\r') {
                sanitized.append("\\r");
            } else if (c == '\n') {
                sanitized.append("\\n");
            } else if (c != '\t' && (Character.isISOControl(c) || c == '\u2028' || c == '\u2029')) {
                sanitized.append(String.format("\\u%04x", (int) c));
            } else {
                sanitized.append(c);
            }
        }
        return sanitized.toString();
    }
}
