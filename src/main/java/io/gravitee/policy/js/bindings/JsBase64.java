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
package io.gravitee.policy.js.bindings;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.graalvm.polyglot.HostAccess;

public class JsBase64 {

    private final int maxStringLength;

    public JsBase64(int maxStringLength) {
        this.maxStringLength = maxStringLength;
    }

    @HostAccess.Export
    public String encode(String input) {
        if (input == null) throw new IllegalArgumentException("encode requires a string argument");
        // Each character takes at least one UTF-8 byte: reject before encoding when even that is too long
        checkLength(encodedLength(input.length()));
        return encodeBytes(input.getBytes(StandardCharsets.UTF_8));
    }

    String encodeBytes(byte[] bytes) {
        checkEncodable(bytes.length);
        return Base64.getEncoder().encodeToString(bytes);
    }

    void checkEncodable(long byteLength) {
        checkLength(encodedLength(byteLength));
    }

    @HostAccess.Export
    public String decode(String input) {
        if (input == null) throw new IllegalArgumentException("decode requires a string argument");
        return new String(Base64.getDecoder().decode(input), StandardCharsets.UTF_8);
    }

    private static long encodedLength(long byteLength) {
        return 4 * ((byteLength + 2) / 3);
    }

    private void checkLength(long length) {
        if (length > maxStringLength) {
            throw new IllegalArgumentException("Invalid string length");
        }
    }
}
