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

import io.gravitee.node.logging.NodeLoggerFactory;
import io.reactivex.rxjava3.core.Completable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;

/**
 * Runs scripts on threads of their own rather than on gateway workers. When every thread is busy and the queue is
 * full, a script fails at once.
 */
public final class ScriptExecutor {

    private static final Logger log = NodeLoggerFactory.getLogger(ScriptExecutor.class);

    public static final int DEFAULT_THREADS = 16;
    private static final int QUEUE_SIZE = 1_000;

    private static volatile ScriptExecutor shared;

    private final ThreadPoolExecutor pool;

    ScriptExecutor(int threads, int queueSize) {
        var count = new AtomicInteger();
        pool = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queueSize), r -> {
            var t = new Thread(r, "graaljs-script-" + count.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * The executor shared by every script of the gateway. Its size is set by the first call.
     */
    public static ScriptExecutor shared(int threads) {
        var current = shared;
        if (current == null) {
            synchronized (ScriptExecutor.class) {
                current = shared;
                if (current == null) {
                    current = new ScriptExecutor(threads, QUEUE_SIZE);
                    shared = current;
                    log.info("JavaScript policy runs scripts on {} threads", threads);
                }
            }
        }
        return current;
    }

    /**
     * A script still waiting after {@code maxWaitMs} does not start and fails with a {@link RejectedExecutionException}.
     */
    public Completable run(long maxWaitMs, Runnable script) {
        return Completable.create(emitter -> {
            long submitted = System.nanoTime();
            try {
                pool.execute(() -> {
                    if (emitter.isDisposed()) {
                        return;
                    }
                    if (System.nanoTime() - submitted > TimeUnit.MILLISECONDS.toNanos(maxWaitMs)) {
                        emitter.tryOnError(new RejectedExecutionException("Script waited too long to start"));
                        return;
                    }
                    try {
                        script.run();
                        emitter.onComplete();
                    } catch (Throwable t) {
                        emitter.tryOnError(t);
                    }
                });
            } catch (RejectedExecutionException e) {
                emitter.tryOnError(e);
            }
        });
    }
}
