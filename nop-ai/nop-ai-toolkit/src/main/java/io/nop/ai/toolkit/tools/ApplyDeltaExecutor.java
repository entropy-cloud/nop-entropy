package io.nop.ai.toolkit.tools;

import io.nop.ai.toolkit.api.IToolExecuteContext;
import io.nop.ai.toolkit.api.IToolExecutor;
import io.nop.ai.toolkit.fs.IToolFileSystem;
import io.nop.ai.toolkit.model.AiToolCall;
import io.nop.ai.toolkit.model.AiToolCallResult;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.json.CompactXNodeToJsonTransformer;
import io.nop.xlang.delta.DeltaMerger;
import io.nop.xlang.xdsl.DslModelHelper;
import io.nop.xlang.xdsl.XDslKeys;
import java.util.concurrent.CompletionStage;

public class ApplyDeltaExecutor implements IToolExecutor {
    public static final String TOOL_NAME = "apply-delta";

    /**
     * 3.2-C8-008（plan 2557 裁定 H）：既有 10M 读回帽提为命名常量并补回归钉
     * （TestFileToolOutputClamps）——帽面不回退。
     */
    public static final int MAX_READ_CHARS = 10_000_000;

    private static final int DELTA_READ_CHARS = 1_000_000;

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public CompletionStage<AiToolCallResult> executeAsync(AiToolCall call, IToolExecuteContext context) {
        return context.getExecutor().submit(() -> doExecute(call, context));
    }

    private AiToolCallResult doExecute(AiToolCall call, IToolExecuteContext context) {
        try {
            IToolFileSystem fs = context.getFileSystem();
            if (fs == null) {
                return AiToolCallResult.errorResult(call.getId(), "File system not available");
            }

            String path = call.attrText("path", "");
            if (path.isEmpty()) {
                return AiToolCallResult.errorResult(call.getId(), "Path is required");
            }

            String format = call.attrText("format");
            String baseFormat = ApplyDeltaFormatCodec.resolveFormat(format, path);

            String deltaPath = call.attrText("deltaPath");
            XNode deltaContentNode = call.childNode("deltaContent");
            boolean dryRun = call.attrBoolean("dryRun", false);

            if (!fs.exists(path)) {
                return AiToolCallResult.errorResult(call.getId(), "Target file does not exist: " + path);
            }

            boolean hasDeltaContent = deltaContentNode != null && deltaContentNode.hasChild();
            boolean hasDeltaPath = deltaPath != null && !deltaPath.isEmpty();
            if (!hasDeltaContent && !hasDeltaPath) {
                return AiToolCallResult.errorResult(call.getId(), "Either deltaContent or deltaPath is required");
            }

            String mergedContent;
            if ("xml".equals(baseFormat)) {
                mergedContent = mergeXml(fs, path, format, deltaPath, deltaContentNode, hasDeltaContent, hasDeltaPath);
            } else {
                mergedContent = mergeJsonOrYaml(fs, path, baseFormat, format, deltaPath,
                        deltaContentNode, hasDeltaContent, hasDeltaPath);
            }

            if (dryRun) {
                return AiToolCallResult.successResult(call.getId(), mergedContent);
            }
            fs.writeText(path, mergedContent, false);
            return AiToolCallResult.successResult(call.getId(),
                    "Delta applied successfully. File updated: " + path);
        } catch (Exception e) {
            return AiToolCallResult.errorResult(call.getId(), String.valueOf(e));
        }
    }

    private String mergeXml(IToolFileSystem fs, String path, String format, String deltaPath,
                            XNode deltaContentNode, boolean hasDeltaContent, boolean hasDeltaPath) {
        XNode deltaNode;
        if (hasDeltaContent) {
            // deltaContent 始终是 XML 形态，且优先于 deltaPath
            deltaNode = deltaContentNode.child(0);
        } else {
            String deltaFormat = ApplyDeltaFormatCodec.resolveFormat(format, deltaPath);
            String deltaText = fs.readText(deltaPath, DELTA_READ_CHARS).getContent();
            deltaNode = ApplyDeltaFormatCodec.parse(deltaText, deltaFormat);
        }

        String baseContent = fs.readText(path, MAX_READ_CHARS).getContent();
        XNode baseNode = ApplyDeltaFormatCodec.parse(baseContent, "xml");

        new DeltaMerger(XDslKeys.DEFAULT).merge(baseNode, deltaNode, null, false);
        return baseNode.xml();
    }

    private String mergeJsonOrYaml(IToolFileSystem fs, String path, String baseFormat, String explicitFormat,
                                   String deltaPath, XNode deltaContentNode,
                                   boolean hasDeltaContent, boolean hasDeltaPath) {
        String baseText = fs.readText(path, MAX_READ_CHARS).getContent();
        Object basePlain = ApplyDeltaFormatCodec.parsePlain(baseText, baseFormat);
        String schemaPath = ApplyDeltaJsonMerger.schemaPath(basePlain);

        String deltaText = null;
        String deltaFormat = null;
        if (!hasDeltaContent) {
            deltaFormat = ApplyDeltaFormatCodec.resolveFormat(explicitFormat, deltaPath);
            deltaText = fs.readText(deltaPath, DELTA_READ_CHARS).getContent();
        }

        if (schemaPath != null) {
            // 带 x:schema：标准 XDSL 链路——xdef 解析为 XNode，DeltaMerger 按 x: 命名空间合并
            XNode baseNode = DslModelHelper.dslModelToXNode(schemaPath, basePlain);
            Object deltaPlain = hasDeltaContent
                    ? deltaFromXNode(deltaContentNode.child(0))
                    : ("xml".equals(deltaFormat)
                        ? deltaFromXNode(ApplyDeltaFormatCodec.parse(deltaText, "xml"))
                        : ApplyDeltaFormatCodec.parsePlain(deltaText, deltaFormat));
            XNode deltaNode = DslModelHelper.dslModelToXNode(schemaPath, deltaPlain);
            return ApplyDeltaJsonMerger.mergeSchemaNodesAndSerialize(baseNode, deltaNode, schemaPath, baseFormat);
        }

        Object delta = hasDeltaContent
                ? deltaFromXNode(deltaContentNode.child(0))
                : ("xml".equals(deltaFormat)
                    ? deltaFromXNode(ApplyDeltaFormatCodec.parse(deltaText, "xml"))
                    : ApplyDeltaFormatCodec.parsePlain(deltaText, deltaFormat));
        return ApplyDeltaJsonMerger.mergeWithoutSchemaAndSerialize(basePlain, delta, baseFormat);
    }

    /**
     * XML 形态的 delta 节点转普通 Map：属性先编码为 {@code @:} 形式，再由紧凑转换器
     * 解码为 Boolean/Number，避免 XML 属性全是字符串导致标量类型丢失。
     */
    private Object deltaFromXNode(XNode deltaNode) {
        deltaNode.addJsonPrefix();
        return ApplyDeltaFormatCodec.normalize(
                new CompactXNodeToJsonTransformer().transformToObject(deltaNode));
    }
}
