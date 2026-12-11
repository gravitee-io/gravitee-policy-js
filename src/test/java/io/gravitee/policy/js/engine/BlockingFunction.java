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

import java.util.concurrent.CountDownLatch;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;

/**
 * A host function that blocks until it is released.
 */
public class BlockingFunction implements ProxyExecutable, AutoCloseable {

    private final CountDownLatch release = new CountDownLatch(1);

    @Override
    public Object execute(Value... arguments) {
        while (true) {
            try {
                release.await();
                return null;
            } catch (InterruptedException ignored) {
                // keep blocking
            }
        }
    }

    @Override
    public void close() {
        release.countDown();
    }
}
