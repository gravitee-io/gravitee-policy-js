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
package io.gravitee.policy.js;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.gravitee.gateway.reactive.api.context.base.BaseExecutionContext;
import io.gravitee.gateway.reactive.api.context.http.HttpPlainExecutionContext;
import io.gravitee.node.api.configuration.Configuration;
import io.gravitee.policy.js.engine.BlockingFunction;
import io.gravitee.policy.js.engine.GraalJsEngine;
import io.gravitee.policy.js.engine.ScriptExecutor;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

class JsPolicyTest {

    private static final JsPolicy.ScriptLimits LIMITS = new JsPolicy.ScriptLimits(100, ScriptExecutor.DEFAULT_THREADS, 1_000);

    @Nested
    class RunScript {

        @Test
        void should_release_the_caller_when_a_script_never_returns() {
            try (var block = new BlockingFunction()) {
                JsPolicy.runScript("block()", LIMITS, Map.of("block", block), null)
                    .test()
                    .awaitDone(5, TimeUnit.SECONDS)
                    .assertError(TimeoutException.class);
            }
        }

        @Test
        void should_run_scripts_off_the_caller_thread() {
            var thread = new AtomicReference<String>();
            ProxyExecutable record = arguments -> {
                thread.set(Thread.currentThread().getName());
                return null;
            };

            JsPolicy.runScript("record()", LIMITS, Map.of("record", record), null).test().awaitDone(5, TimeUnit.SECONDS).assertComplete();

            assertThat(thread.get()).startsWith("graaljs-script-");
        }

        @Test
        void should_apply_the_string_length_limit() {
            JsPolicy.runScript("'x'.repeat(1000);", LIMITS, Map.of(), null).test().awaitDone(5, TimeUnit.SECONDS).assertComplete();
            JsPolicy.runScript("'x'.repeat(1001);", LIMITS, Map.of(), null)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertError(PolyglotException.class);
        }
    }

    @Nested
    class ToFailure {

        private final Logger logger = mock(Logger.class);
        private final BaseExecutionContext ctx = mock(BaseExecutionContext.class);

        ToFailure() {
            when(ctx.withLogger(any())).thenReturn(logger);
        }

        @Test
        void should_report_a_busy_thread_when_the_deadline_is_reached() {
            assertThat(JsPolicy.toFailure(ctx, new TimeoutException()).message()).isEqualTo("Timeout");
            verify(logger).error("JavaScript execution timed out and its script thread is still busy");
        }

        @Test
        void should_log_a_fixed_message_when_every_thread_is_busy() {
            var failure = JsPolicy.toFailure(ctx, new RejectedExecutionException("pool state"));

            assertThat(failure.message()).isEqualTo("JavaScript execution failed");
            verify(logger).warn("JavaScript execution rejected: every script thread is busy");
        }

        @Test
        void should_log_the_error_on_one_line() {
            JsPolicy.toFailure(ctx, new IllegalStateException("first\nsecond"));

            verify(logger).warn("JavaScript execution failed: {}", "first\\nsecond");
        }
    }

    @Nested
    class ResolveLimits {

        private final Configuration config = mock(Configuration.class);
        private final HttpPlainExecutionContext ctx = mock(HttpPlainExecutionContext.class);
        private final JsPolicy policy = new JsPolicy(new JsPolicyConfiguration());

        ResolveLimits() {
            when(ctx.getComponent(Configuration.class)).thenReturn(config);
            when(config.getProperty(eq("policy.js.timeout"), eq(Long.class), any())).thenReturn(GraalJsEngine.DEFAULT_TIMEOUT_MS);
        }

        @Test
        void should_read_the_settings() {
            stub(8, 5_000);

            assertThat(policy.resolveLimits(ctx)).isEqualTo(new JsPolicy.ScriptLimits(GraalJsEngine.DEFAULT_TIMEOUT_MS, 8, 5_000));
        }

        @Test
        void should_use_the_defaults_for_values_that_are_not_positive() {
            stub(0, -1);

            assertThat(policy.resolveLimits(ctx)).isEqualTo(
                new JsPolicy.ScriptLimits(
                    GraalJsEngine.DEFAULT_TIMEOUT_MS,
                    ScriptExecutor.DEFAULT_THREADS,
                    GraalJsEngine.DEFAULT_MAX_STRING_LENGTH
                )
            );
        }

        @Test
        void should_cap_the_string_length() {
            stub(8, Integer.MAX_VALUE);

            assertThat(policy.resolveLimits(ctx).maxStringLength()).isEqualTo(GraalJsEngine.LIMIT_MAX_STRING_LENGTH);
        }

        @Test
        void should_use_the_defaults_without_a_configuration() {
            assertThat(policy.resolveLimits(mock(HttpPlainExecutionContext.class))).isEqualTo(
                new JsPolicy.ScriptLimits(
                    GraalJsEngine.DEFAULT_TIMEOUT_MS,
                    ScriptExecutor.DEFAULT_THREADS,
                    GraalJsEngine.DEFAULT_MAX_STRING_LENGTH
                )
            );
        }

        private void stub(int threads, int maxStringLength) {
            when(config.getProperty(eq("policy.js.threads"), eq(Integer.class), any())).thenReturn(threads);
            when(config.getProperty(eq("policy.js.maxStringLength"), eq(Integer.class), any())).thenReturn(maxStringLength);
        }
    }
}
