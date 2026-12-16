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

import static io.gravitee.common.http.HttpStatusCode.INTERNAL_SERVER_ERROR_500;

import io.gravitee.gateway.api.buffer.Buffer;
import io.gravitee.gateway.api.http.HttpHeaders;
import io.gravitee.gateway.reactive.api.ExecutionFailure;
import io.gravitee.gateway.reactive.api.context.base.BaseExecutionContext;
import io.gravitee.gateway.reactive.api.context.http.HttpBaseExecutionContext;
import io.gravitee.gateway.reactive.api.context.http.HttpMessageExecutionContext;
import io.gravitee.gateway.reactive.api.context.http.HttpPlainExecutionContext;
import io.gravitee.gateway.reactive.api.message.Message;
import io.gravitee.gateway.reactive.api.policy.http.HttpPolicy;
import io.gravitee.node.api.configuration.Configuration;
import io.gravitee.node.logging.NodeLoggerFactory;
import io.gravitee.policy.js.bindings.JsBase64;
import io.gravitee.policy.js.bindings.JsContext;
import io.gravitee.policy.js.bindings.JsMessage;
import io.gravitee.policy.js.bindings.JsPolicyResult;
import io.gravitee.policy.js.bindings.JsRequest;
import io.gravitee.policy.js.bindings.JsResponse;
import io.gravitee.policy.js.engine.GraalJsEngine;
import io.gravitee.policy.js.engine.LogSanitizer;
import io.gravitee.policy.js.engine.ScriptExecutor;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.MaybeTransformer;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.vertx.core.Vertx;
import io.vertx.rxjava3.RxHelper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.slf4j.Logger;

public class JsPolicy implements HttpPolicy {

    private static final Logger log = NodeLoggerFactory.getLogger(JsPolicy.class);
    private static final String ERROR_KEY = "JS_EXECUTION_FAILURE";
    private static final String TIMEOUT_PROPERTY = "policy.js.timeout";
    private static final String CONSOLE_PROPERTY = "policy.js.console";
    private static final String THREADS_PROPERTY = "policy.js.threads";
    private static final String MAX_STRING_LENGTH_PROPERTY = "policy.js.maxStringLength";
    private static final long MIN_TIMEOUT_MS = 10;
    private static final long MAX_TIMEOUT_MS = 10_000;
    private static final long MAX_QUEUE_WAIT_MS = 1_000;
    private static final long DEADLINE_GRACE_MS = 1_000;

    private final JsPolicyConfiguration configuration;

    public JsPolicy(JsPolicyConfiguration configuration) {
        this.configuration = configuration;
    }

    @Override
    public String id() {
        return "js";
    }

    @Override
    public Completable onRequest(HttpPlainExecutionContext ctx) {
        return execute(ctx, Phase.REQUEST);
    }

    @Override
    public Completable onResponse(HttpPlainExecutionContext ctx) {
        return execute(ctx, Phase.RESPONSE);
    }

    @Override
    public Completable onMessageRequest(HttpMessageExecutionContext ctx) {
        return ctx.request().onMessage(message -> runMessageScript(ctx, message));
    }

    @Override
    public Completable onMessageResponse(HttpMessageExecutionContext ctx) {
        return ctx.response().onMessage(message -> runMessageScript(ctx, message));
    }

    private Completable execute(HttpPlainExecutionContext ctx, Phase phase) {
        String script = configuration.getScript();
        if (script == null || script.isBlank()) {
            return Completable.complete();
        }
        if (configuration.isReadContent()) {
            return executeWithBody(ctx, script, phase);
        }
        return executeWithoutBody(ctx, script);
    }

    private Completable executeWithoutBody(HttpPlainExecutionContext ctx, String script) {
        var result = new JsPolicyResult();
        var limits = resolveLimits(ctx);
        var bindings = buildBindings(ctx, result, new JsBase64(limits.maxStringLength()));
        var logger = isConsoleEnabled(ctx) ? ctx.withLogger(log) : null;
        return runScript(script, limits, bindings, logger)
            .onErrorResumeNext(e -> ctx.interruptWith(toFailure(ctx, e)))
            .andThen(Completable.defer(() -> checkResult(ctx, result)));
    }

    private Completable executeWithBody(HttpPlainExecutionContext ctx, String script, Phase phase) {
        var result = new JsPolicyResult();
        var limits = resolveLimits(ctx);
        var base64 = new JsBase64(limits.maxStringLength());
        var jsRequest = new JsRequest(ctx.request(), base64);
        var jsResponse = new JsResponse(ctx.response(), base64);
        var bindings = buildBindings(ctx, result, jsRequest, jsResponse, base64);
        var logger = isConsoleEnabled(ctx) ? ctx.withLogger(log) : null;
        boolean override = configuration.isOverrideContent();
        boolean isRequest = phase == Phase.REQUEST;
        MaybeTransformer<Buffer, Buffer> transformer = upstream ->
            upstream
                .defaultIfEmpty(Buffer.buffer())
                .flatMapMaybe(body -> {
                    if (isRequest) {
                        jsRequest.content(body.toString());
                    } else {
                        jsResponse.content(body.toString());
                    }
                    return runScript(script, limits, bindings, logger)
                        .onErrorResumeNext(e -> ctx.interruptBodyWith(toFailure(ctx, e)).ignoreElement())
                        .andThen(Completable.defer(() -> checkResult(ctx, result)))
                        .andThen(
                            Maybe.fromCallable(() -> {
                                if (!override) return body;
                                String content = isRequest ? jsRequest.content() : jsResponse.content();
                                var headers = isRequest ? ctx.request().headers() : ctx.response().headers();
                                return replaceBody(content, headers);
                            })
                        );
                });

        if (isRequest) {
            return ctx.request().onBody(transformer);
        } else {
            return ctx.response().onBody(transformer);
        }
    }

    private Maybe<Message> runMessageScript(HttpMessageExecutionContext ctx, Message message) {
        String script = configuration.getScript();
        if (script == null || script.isBlank()) {
            return Maybe.just(message);
        }
        var result = new JsPolicyResult();
        var limits = resolveLimits(ctx);
        var bindings = buildMessageBindings(ctx, message, result, new JsBase64(limits.maxStringLength()));
        var logger = isConsoleEnabled(ctx) ? ctx.withLogger(log) : null;
        return runScript(script, limits, bindings, logger)
            .onErrorResumeNext(e -> ctx.interruptMessageWith(toFailure(ctx, e)).ignoreElement())
            .andThen(Completable.defer(() -> checkResult(ctx, result)))
            .andThen(Maybe.just(message));
    }

    private Completable checkResult(HttpPlainExecutionContext ctx, JsPolicyResult result) {
        if (result.isFailed()) {
            return ctx.interruptWith(toResultFailure(result));
        }
        return Completable.complete();
    }

    private Completable checkResult(HttpMessageExecutionContext ctx, JsPolicyResult result) {
        if (result.isFailed()) {
            return ctx.interruptMessageWith(toResultFailure(result)).ignoreElement();
        }
        return Completable.complete();
    }

    private ExecutionFailure toResultFailure(JsPolicyResult result) {
        return new ExecutionFailure(result.getCode()).key(result.getKey()).message(result.getError()).contentType(result.getContentType());
    }

    private Map<String, Object> buildBindings(HttpBaseExecutionContext ctx, JsPolicyResult result, JsBase64 base64) {
        return buildBindings(ctx, result, new JsRequest(ctx.request(), base64), new JsResponse(ctx.response(), base64), base64);
    }

    private Map<String, Object> buildBindings(
        HttpBaseExecutionContext ctx,
        JsPolicyResult result,
        JsRequest jsRequest,
        JsResponse jsResponse,
        JsBase64 base64
    ) {
        var bindings = new LinkedHashMap<String, Object>();
        bindings.put("request", jsRequest);
        bindings.put("response", jsResponse);
        bindings.put("context", new JsContext(ctx));
        bindings.put("result", result);
        bindings.put("State", Map.of("SUCCESS", JsPolicyResult.State.SUCCESS, "FAILURE", JsPolicyResult.State.FAILURE));
        bindings.put("Base64", base64);
        bindings.put(
            "atob",
            (ProxyExecutable) args -> {
                if (args.length == 0 || args[0].isNull()) throw new IllegalArgumentException("atob requires a string argument");
                return base64.decode(args[0].asString());
            }
        );
        bindings.put(
            "btoa",
            (ProxyExecutable) args -> {
                if (args.length == 0 || args[0].isNull()) throw new IllegalArgumentException("btoa requires a string argument");
                return base64.encode(args[0].asString());
            }
        );
        return bindings;
    }

    private Map<String, Object> buildMessageBindings(
        HttpBaseExecutionContext ctx,
        Message message,
        JsPolicyResult result,
        JsBase64 base64
    ) {
        var bindings = buildBindings(ctx, result, base64);
        bindings.put("message", new JsMessage(message, base64));
        return bindings;
    }

    private static Buffer replaceBody(String content, HttpHeaders headers) {
        Buffer buffer = Buffer.buffer(content != null ? content : "");
        headers.set("Content-Length", String.valueOf(buffer.length()));
        return buffer;
    }

    enum Phase {
        REQUEST,
        RESPONSE,
    }

    // A script starts within MAX_QUEUE_WAIT_MS or not at all, so a script that runs always started well before the
    // deadline. The deadline releases the request whatever happens to the script thread.
    static Completable runScript(String script, ScriptLimits limits, Map<String, Object> bindings, Logger logger) {
        return ScriptExecutor.shared(limits.threads())
            .run(MAX_QUEUE_WAIT_MS, () -> GraalJsEngine.eval(script, limits.timeoutMs(), limits.maxStringLength(), bindings, logger))
            .timeout(MAX_QUEUE_WAIT_MS + limits.timeoutMs() + DEADLINE_GRACE_MS, TimeUnit.MILLISECONDS)
            .observeOn(eventLoopScheduler());
    }

    private static Scheduler eventLoopScheduler() {
        var vertxCtx = Vertx.currentContext();
        if (vertxCtx != null) {
            return RxHelper.scheduler(vertxCtx);
        }
        return Schedulers.computation();
    }

    private long resolveTimeout(HttpBaseExecutionContext ctx) {
        Configuration config = ctx.getComponent(Configuration.class);
        if (config == null) {
            return GraalJsEngine.DEFAULT_TIMEOUT_MS;
        }
        long timeout = config.getProperty(TIMEOUT_PROPERTY, Long.class, GraalJsEngine.DEFAULT_TIMEOUT_MS);
        return Math.max(MIN_TIMEOUT_MS, Math.min(timeout, MAX_TIMEOUT_MS));
    }

    ScriptLimits resolveLimits(HttpBaseExecutionContext ctx) {
        Configuration config = ctx.getComponent(Configuration.class);
        if (config == null) {
            return new ScriptLimits(
                GraalJsEngine.DEFAULT_TIMEOUT_MS,
                ScriptExecutor.DEFAULT_THREADS,
                GraalJsEngine.DEFAULT_MAX_STRING_LENGTH
            );
        }
        int threads = config.getProperty(THREADS_PROPERTY, Integer.class, ScriptExecutor.DEFAULT_THREADS);
        int maxStringLength = config.getProperty(MAX_STRING_LENGTH_PROPERTY, Integer.class, GraalJsEngine.DEFAULT_MAX_STRING_LENGTH);
        return new ScriptLimits(
            resolveTimeout(ctx),
            threads > 0 ? threads : ScriptExecutor.DEFAULT_THREADS,
            maxStringLength > 0 ? Math.min(maxStringLength, GraalJsEngine.LIMIT_MAX_STRING_LENGTH) : GraalJsEngine.DEFAULT_MAX_STRING_LENGTH
        );
    }

    record ScriptLimits(long timeoutMs, int threads, int maxStringLength) {}

    private boolean isConsoleEnabled(HttpBaseExecutionContext ctx) {
        Configuration config = ctx.getComponent(Configuration.class);
        if (config == null) {
            return false;
        }
        return config.getProperty(CONSOLE_PROPERTY, Boolean.class, false);
    }

    static ExecutionFailure toFailure(BaseExecutionContext ctx, Throwable e) {
        String message;
        if (e instanceof PolyglotException pe && pe.isCancelled()) {
            ctx.withLogger(log).warn("JavaScript execution timed out");
            message = "Timeout";
        } else if (e instanceof TimeoutException) {
            ctx.withLogger(log).error("JavaScript execution timed out and its script thread is still busy");
            message = "Timeout";
        } else if (e instanceof RejectedExecutionException) {
            ctx.withLogger(log).warn("JavaScript execution rejected: every script thread is busy");
            message = "JavaScript execution failed";
        } else {
            ctx.withLogger(log).warn("JavaScript execution failed: {}", LogSanitizer.sanitize(e.getMessage()));
            message = "JavaScript execution failed";
        }
        return new ExecutionFailure(INTERNAL_SERVER_ERROR_500).key(ERROR_KEY).message(message);
    }
}
