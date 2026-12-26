package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.core.model.LlmModel;
import io.nop.api.core.json.JSON;
import io.nop.autotest.junit.JunitBaseTestCase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Plan 2670 WI2 Phase B — E-1 真实 agent 报文 round-trip 回归（Fixture 回归入库）。
 * <p>
 * 数据源：{@code ai-dev/testing/fixtures/e1/<agent>/<case>/}（三家 agent 对本地
 * llama-server 绕网关直连的抓包产物，OpenAI chat-completions wire 格式；录制环境见
 * 同目录 README.md）。每个 case 走完整路径：wire request.json → parseRequestBody →
 * canonical → buildBody → parseRequestBody 语义 diff 为零；非流式 response.json →
 * parseResponse → buildResponse → parseResponse 语义 diff 为零；stream.sse →
 * parseStreamChunks → 累积器 → 与 codec 流式 round-trip 后的累积器语义等价。
 * <p>
 * 语义 diff 复用 Phase A 的 {@link DialectRoundTripSupport}（结构化字段基准，白名单化）。
 * <p>
 * fixture 缺失时经 JUnit assumption 跳过（assumption 违例在测试报告中显式记为 skipped，
 * 不是静默通过）；本仓库内 fixture 常驻，check 路径恒为真实执行。
 */
public class TestE1RealTrafficRoundTrip extends JunitBaseTestCase {

    private static Path fixtureRoot;

    @BeforeAll
    static void locateFixtures() {
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (Path p = dir; p != null; p = p.getParent()) {
            Path candidate = p.resolve("ai-dev/testing/fixtures/e1");
            if (Files.isDirectory(candidate)) {
                fixtureRoot = candidate;
                break;
            }
        }
    }

    private static List<Path> cases(String agent) throws IOException {
        assumeTrue(fixtureRoot != null, "E-1 fixture root ai-dev/testing/fixtures/e1 not found");
        Path agentDir = fixtureRoot.resolve(agent);
        assumeTrue(Files.isDirectory(agentDir), "E-1 agent fixture dir missing: " + agent);
        List<Path> cases = new ArrayList<>();
        try (Stream<Path> files = Files.list(agentDir)) {
            files.filter(Files::isDirectory).filter(d -> Files.exists(d.resolve("request.json")))
                    .sorted().forEach(cases::add);
        }
        assumeTrue(!cases.isEmpty(), "no E-1 fixtures recorded for agent " + agent);
        return cases;
    }

    private OpenAiDialect dialect() {
        return new OpenAiDialect();
    }

    private LlmModel config() {
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);
        return config;
    }

    /**
     * 端到端路径（Minimum Rules #22）：wire 文件 → codec → canonical → codec 回 wire，
     * 再回 canonical，语义 diff 为零。请求与响应两方向。
     */
    private void assertCaseRoundTrip(Path caseDir) throws IOException {
        OpenAiDialect dialect = dialect();
        LlmModel config = config();
        String model = "startlux";

        // ---- 请求方向：wire → canonical → wire → canonical ----
        @SuppressWarnings("unchecked")
        Map<String, Object> wireRequest =
                (Map<String, Object>) JSON.parse(
                        Files.readString(caseDir.resolve("request.json"), StandardCharsets.UTF_8));
        ChatRequest canonical = dialect.parseRequestBody(wireRequest);
        assertNotNull(canonical, "parseRequestBody result");
        assertFalse(canonical.getMessages().isEmpty(), caseDir + " messages empty");
        DialectRoundTripSupport.assertRequestRoundTrip(dialect, config, canonical, model);

        // ---- 响应方向（非流式，若有）：wire → canonical → wire → canonical ----
        Path responseJson = caseDir.resolve("response.json");
        if (Files.exists(responseJson)) {
            String responseBody = Files.readString(responseJson, StandardCharsets.UTF_8);
            ChatResponse parsed = dialect.parseResponse(responseBody, config);
            assertNotNull(parsed, "parseResponse result");
            DialectRoundTripSupport.assertResponseRoundTrip(dialect, config, parsed);
        }

        // ---- 流式方向（若有）：wire SSE → canonical chunks → 累积器；累积器输出经
        // buildStreamChunk → parseStreamChunks 流式 round-trip 后语义等价 ----
        Path sse = caseDir.resolve("stream.sse");
        if (Files.exists(sse)) {
            List<ChatStreamChunkHolder> wireChunks = new ArrayList<>();
            wireChunks.addAll(readSseDataLines(sse));
            assertFalse(wireChunks.isEmpty(), caseDir + " stream.sse has no data lines");
            List<io.nop.ai.api.chat.stream.ChatStreamChunk> canonicalChunks = new ArrayList<>();
            for (ChatStreamChunkHolder holder : wireChunks) {
                canonicalChunks.addAll(dialect.parseStreamChunks(holder.json()));
            }
            DialectRoundTripSupport.StreamAccumulator direct =
                    DialectRoundTripSupport.accumulateStream(canonicalChunks);
            // 同一批 canonical chunks 过 codec 双向（buildStreamChunk → parseStreamChunks）
            // 再累积：两累积器必须语义等价（真实流过 codec 无损）。
            DialectRoundTripSupport.StreamAccumulator viaCodec =
                    DialectRoundTripSupport.accumulateStream(
                            DialectRoundTripSupport.streamRoundTrip(dialect, canonicalChunks));
            assertEquals(direct.getText(), viaCodec.getText(), caseDir + " stream text");
            assertEquals(direct.getReasoning(), viaCodec.getReasoning(), caseDir + " stream reasoning");
            assertEquals(direct.getFinishReason(), viaCodec.getFinishReason(), caseDir + " stream finish");
            DialectRoundTripSupport.assertMessagesSemanticallyEqual(
                    direct.toMessages(), viaCodec.toMessages());
            assertTrue(direct.getText() != null || direct.getReasoning() != null
                            || !direct.toMessages().isEmpty(),
                    caseDir + " stream accumulated nothing");
        }
    }

    private record ChatStreamChunkHolder(String json) {
    }

    private static List<ChatStreamChunkHolder> readSseDataLines(Path sse) throws IOException {
        List<ChatStreamChunkHolder> result = new ArrayList<>();
        for (String line : Files.readAllLines(sse, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("data:")) {
                continue;
            }
            String payload = trimmed.substring("data:".length()).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) {
                continue;
            }
            result.add(new ChatStreamChunkHolder(payload));
        }
        return result;
    }

    @Test
    public void testOpenCodeRealTrafficRoundTrip() throws IOException {
        for (Path caseDir : cases("opencode")) {
            assertCaseRoundTrip(caseDir);
        }
    }

    @Test
    public void testZCodeRealTrafficRoundTrip() throws IOException {
        for (Path caseDir : cases("zcode")) {
            assertCaseRoundTrip(caseDir);
        }
    }

    @Test
    public void testDshRealTrafficRoundTrip() throws IOException {
        for (Path caseDir : cases("dsh")) {
            assertCaseRoundTrip(caseDir);
        }
    }

    /**
     * E-1 finding #1 修复回归（plan 2670 WI2，原 marker 已翻转为正确性断言）：
     * OpenAI 流式 tool_call 首帧同时携带 {@code id + name + arguments 首片}（ADDED 型，
     * llama-server 真实流量形态）。src 修复后 ADDED 帧拆为「结构帧(ADDED) + arguments
     * 首片(DELTA)」，重组 arguments JSON 完整且合法。证据：
     * {@code ai-dev/testing/fixtures/e1/zcode/tool-loop/002-response.bin}。
     */
    @Test
    public void testOpenAiStreamAddedFrameArgumentsGap() throws IOException {
        assumeTrue(fixtureRoot != null, "E-1 fixture root not found");
        Path sse = fixtureRoot.resolve("zcode/tool-loop/002-response.bin");
        assumeTrue(Files.exists(sse), "E-1 zcode tool-loop stream fixture missing");
        OpenAiDialect dialect = dialect();
        String frame = null;
        for (String line : Files.readAllLines(sse, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("data:") && trimmed.contains("tool_calls")) {
                frame = trimmed.substring("data:".length()).trim();
                break;
            }
        }
        assertNotNull(frame, "no tool_call frame in fixture stream");
        // 全流解析 + 首个 tool_call 槽位重组（修复语义 = ADDED 首片不丢、重组 JSON 合法）
        List<io.nop.ai.api.chat.stream.ChatStreamChunk> chunks = new ArrayList<>();
        for (String line : Files.readAllLines(sse, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("data:") || trimmed.contains("[DONE]")) {
                continue;
            }
            chunks.addAll(dialect.parseStreamChunks(trimmed.substring("data:".length()).trim()));
        }
        io.nop.ai.api.chat.stream.ChatStreamChunk added = null;
        StringBuilder args = new StringBuilder();
        for (io.nop.ai.api.chat.stream.ChatStreamChunk chunk : chunks) {
            if (chunk.getItemType() != io.nop.ai.api.chat.stream.StreamItemType.tool_call) {
                continue;
            }
            if (chunk.getPhase() == io.nop.ai.api.chat.stream.StreamItemPhase.ADDED) {
                if (added == null) {
                    added = chunk;
                }
            } else if (chunk.getPhase() == io.nop.ai.api.chat.stream.StreamItemPhase.DELTA
                    && chunk.getDelta() != null && added != null) {
                args.append(chunk.getDelta());
            }
        }
        assertNotNull(added, "ADDED 结构帧缺失");
        assertNotNull(added.getCallId(), "ADDED 帧必须携带 callId");
        assertNotNull(added.getDelta(), "ADDED 帧必须携带 tool name");
        String callArgs = args.toString();
        assertFalse(callArgs.isEmpty(), "arguments 首片不得丢弃（E-1 finding #1 修复面）");
        // 重组后的 arguments 必须是合法 JSON（修复前缺首片 → 非法）
        Object parsedArgs = JSON.parse(callArgs);
        assertTrue(parsedArgs instanceof Map,
                "reassembled tool arguments must be a JSON object: " + callArgs);
    }

    @Test
    public void testFixtureInventoryMeetsPlanMinimum() throws IOException {
        // 每家 ≥3 组会话且 ≥1 组流式；opencode 必须含 image case（D-4 录制面）。
        assumeTrue(fixtureRoot != null, "E-1 fixture root not found");
        for (String agent : new String[]{"opencode", "zcode", "dsh"}) {
            List<Path> caseDirs = cases(agent);
            assertTrue(caseDirs.size() >= 3, agent + " case count " + caseDirs.size() + " < 3");
            long streamed = 0;
            for (Path caseDir : caseDirs) {
                if (Files.exists(caseDir.resolve("stream.sse"))) {
                    streamed++;
                }
            }
            assertTrue(streamed >= 1, agent + " has no streamed case");
        }
        assertTrue(Files.exists(fixtureRoot.resolve("opencode/image/request.json")),
                "opencode image case missing");
    }
}
