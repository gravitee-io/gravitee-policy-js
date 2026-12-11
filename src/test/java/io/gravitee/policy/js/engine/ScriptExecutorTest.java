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

import io.reactivex.rxjava3.observers.TestObserver;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ScriptExecutorTest {

    @Test
    void should_run_scripts_on_threads_of_its_own() {
        var thread = new AtomicReference<String>();

        new ScriptExecutor(1, 1)
            .run(5_000, () -> thread.set(Thread.currentThread().getName()))
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertComplete();

        assertThat(thread.get()).startsWith("graaljs-script-");
    }

    @Test
    void should_fail_at_once_when_every_thread_and_the_queue_are_busy() throws InterruptedException {
        var executor = new ScriptExecutor(1, 1);
        var release = occupy(executor);
        try {
            executor.run(5_000, () -> {}).subscribe();

            executor
                .run(5_000, () -> {})
                .test()
                .assertError(RejectedExecutionException.class);
        } finally {
            release.countDown();
        }
    }

    @Test
    void should_skip_a_script_whose_caller_gave_up() throws InterruptedException {
        var executor = new ScriptExecutor(1, 2);
        var ran = new AtomicBoolean();
        var release = occupy(executor);
        try {
            executor
                .run(5_000, () -> ran.set(true))
                .subscribe()
                .dispose();
        } finally {
            release.countDown();
        }

        executor
            .run(5_000, () -> {})
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertComplete();
        assertThat(ran).isFalse();
    }

    @Test
    void should_not_start_a_script_that_waited_too_long() throws InterruptedException {
        var executor = new ScriptExecutor(1, 1);
        var ran = new AtomicBoolean();
        var release = occupy(executor);
        TestObserver<Void> late;
        try {
            late = executor.run(0, () -> ran.set(true)).test();
        } finally {
            release.countDown();
        }

        late.awaitDone(5, TimeUnit.SECONDS).assertError(RejectedExecutionException.class);
        assertThat(ran).isFalse();
    }

    private static CountDownLatch occupy(ScriptExecutor executor) throws InterruptedException {
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        executor
            .run(5_000, () -> {
                running.countDown();
                await(release);
            })
            .subscribe();
        assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();
        return release;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
