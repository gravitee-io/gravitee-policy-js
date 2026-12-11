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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LogSanitizerTest {

    @Test
    void should_keep_a_message_on_one_line() {
        assertThat(LogSanitizer.sanitize("first\r\nsecond")).isEqualTo("first\\r\\nsecond");
    }

    @ParameterizedTest
    @ValueSource(strings = { "\u0085", "\u2028", "\u2029", "\u001b", "\u0000" })
    void should_escape_other_line_breaks_and_control_characters(String character) {
        assertThat(LogSanitizer.sanitize("first" + character + "second")).isEqualTo(
            "first" + String.format("\\u%04x", (int) character.charAt(0)) + "second"
        );
    }

    @Test
    void should_keep_tabs_and_text() {
        assertThat(LogSanitizer.sanitize("key\tvalue é")).isEqualTo("key\tvalue é");
    }

    @Test
    void should_keep_console_lines_on_one_line() {
        var lines = new ArrayList<String>();
        try (var out = new Slf4jOutputStream((format, arg) -> lines.add((String) arg))) {
            for (byte b : "first\rsecond\n".getBytes(StandardCharsets.UTF_8)) {
                out.write(b);
            }
        }

        assertThat(lines).containsExactly("first\\rsecond");
    }

    @Test
    void should_accept_null() {
        assertThat(LogSanitizer.sanitize(null)).isNull();
    }
}
