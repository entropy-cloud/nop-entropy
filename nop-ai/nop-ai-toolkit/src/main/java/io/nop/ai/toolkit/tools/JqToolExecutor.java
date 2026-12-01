package io.nop.ai.toolkit.tools;

import io.nop.ai.toolkit.api.IToolExecuteContext;
import io.nop.ai.toolkit.api.IToolExecutor;
import io.nop.ai.toolkit.fs.IToolFileSystem;
import io.nop.ai.toolkit.fs.TextResult;
import io.nop.ai.toolkit.model.AiToolCall;
import io.nop.ai.toolkit.model.AiToolCallResult;
import io.nop.api.core.time.CoreMetrics;
import io.nop.api.core.util.ICancelToken;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.json.JsonTool;
import io.nop.jq.IJsonQuery;
import io.nop.jq.JqEngine;
import io.nop.jq.file.JqFileSupport;
import io.nop.jq.file.JqFileSupport.DataFormat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * AI Tool executor for jq-style JSON/YAML queries and structured file updates.
 *
 * <p>Resource-guard wiring (R1.3 / P1-1.9-001): the context cancel token cancels
 * the running computation, the context deadline is enforced inside jq evaluation
 * and fail-fast at entry, and {@code $ENV}/{@code env} only see the sandboxed
 * context envs.
 *
 * <p>File mode is an explicit extension of upstream jq: {@code path} selects a
 * JSON/YAML file, {@code write}/{@code dryRun} request an update. The jq engine
 * remains a pure transform; parse, format detection, single-output discipline
 * and serialization are delegated to {@link JqFileSupport}.
 */
public class JqToolExecutor implements IToolExecutor {
    public static final String TOOL_NAME = "jq";
    public static final int MAX_READ_CHARS = 10_000_000;

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public CompletionStage<AiToolCallResult> executeAsync(AiToolCall request, IToolExecuteContext context) {
        CompletableFuture<AiToolCallResult> future = context.getExecutor().submit(
                () -> doExecute(request, context));

        ICancelToken cancelToken = context.getCancelToken();
        if (cancelToken != null) {
            // cancel(true): interrupt the worker thread so jq evaluation
            // checkpoints (checkOutputLimit) terminate the computation.
            Consumer<String> onCancel = reason -> future.cancel(true);
            cancelToken.appendOnCancel(onCancel);
            future.whenComplete((result, error) -> cancelToken.removeOnCancel(onCancel));
        }
        return future;
    }

    private AiToolCallResult doExecute(AiToolCall call, IToolExecuteContext context) {
        try {
            String expression = call.childText("expression", "");
            if (expression.isEmpty()) {
                return AiToolCallResult.errorResult(call.getId(), "jq expression is required");
            }

            String path = call.attrText("path");
            boolean hasPath = !StringHelper.isBlank(path);
            String data = call.childText("data", "");
            if (!hasPath && data.isEmpty()) {
                return AiToolCallResult.errorResult(call.getId(), "JSON data is required");
            }

            boolean write = call.attrBoolean("write", false);
            boolean dryRun = call.attrBoolean("dryRun", false);
            boolean backup = call.attrBoolean("backup", false);
            if ((write || dryRun || backup) && !hasPath) {
                return AiToolCallResult.errorResult(call.getId(),
                        "write/dryRun/backup require a path attribute");
            }

            long expireAt = context.getExpireAt();
            if (expireAt > 0 && CoreMetrics.currentTimeMillis() > expireAt) {
                return AiToolCallResult.errorResult(call.getId(), "jq tool call deadline already exceeded");
            }

            String text;
            DataFormat inputFormat;
            IToolFileSystem fs = null;
            if (hasPath) {
                fs = context.getFileSystem();
                if (fs == null) {
                    return AiToolCallResult.errorResult(call.getId(), "File system not available");
                }
                if (!fs.exists(path)) {
                    return AiToolCallResult.errorResult(call.getId(), "Target file does not exist: " + path);
                }
                TextResult fileResult = fs.readText(path, MAX_READ_CHARS);
                text = fileResult.getContent();
                inputFormat = JqFileSupport.detectFormat(path, explicitFormat(call.attrText("inputFormat")));
            } else {
                text = data;
                inputFormat = JqFileSupport.detectFormat(null, explicitFormat(call.attrText("inputFormat")));
            }

            // Legacy <data> calls were strict JSON; keep that behavior. File input
            // stays non-strict (matching the CLI) so comment/tailing-comma JSON works.
            Object root = JqFileSupport.parse(text, inputFormat, !hasPath);

            IJsonQuery query = JqEngine.compile(expression);
            List<Object> results = query.apply(root, context.getEnvs(), expireAt);

            boolean update = hasPath && (write || dryRun);
            if (!update) {
                StringBuilder output = new StringBuilder();
                for (int i = 0; i < results.size(); i++) {
                    if (i > 0) output.append("\n");
                    Object result = results.get(i);
                    if (result == null) {
                        output.append("null");
                    } else if (result instanceof String) {
                        output.append(result);
                    } else {
                        output.append(JsonTool.stringify(result));
                    }
                }
                return AiToolCallResult.successResult(call.getId(), output.toString());
            }

            JqFileSupport.requireSingleOutput(results);

            DataFormat outputFormat = JqFileSupport.detectFormat(path, explicitFormat(call.attrText("outputFormat")));
            String content = JqFileSupport.serialize(
                    JqFileSupport.normalizeNumbers(results.get(0)), outputFormat);

            if (dryRun) {
                return AiToolCallResult.successResult(call.getId(), content, path);
            }

            if (backup) {
                fs.copy(path, path + ".bak", false, true);
            }
            fs.writeText(path, content, false);
            return AiToolCallResult.successResult(call.getId(),
                    "jq update applied successfully. File updated: " + path, path);
        } catch (io.nop.jq.runtime.JqCancellationException e) {
            return AiToolCallResult.errorResult(call.getId(), e.errorMessage());
        } catch (io.nop.jq.runtime.JqHaltException e) {
            return AiToolCallResult.errorResult(call.getId(), e.errorMessage());
        } catch (io.nop.jq.runtime.JqRuntimeException e) {
            return AiToolCallResult.errorResult(call.getId(), e.errorMessage());
        } catch (Exception e) {
            return AiToolCallResult.errorResult(call.getId(), e.toString());
        }
    }

    private static String explicitFormat(String value) {
        if (StringHelper.isBlank(value) || "auto".equalsIgnoreCase(value.trim()))
            return null;
        return value;
    }
}
