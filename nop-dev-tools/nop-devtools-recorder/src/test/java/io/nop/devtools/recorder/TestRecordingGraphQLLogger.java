/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.graphql.GraphQLResponseBean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.devtools.recorder.RecordingConstants.HEADER_NOP_SERVER_SEQ;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link RecordingGraphQLLogger} 采集语义（plan 2598 Phase 3）：完成序 nop-server-seq 回写、
 * 归档帧、无录制上下文跳过、防御性隔离。装配接线本身 deferred（见类注释），此处验证类行为。
 */
class TestRecordingGraphQLLogger {
    private RecordingSessionManager manager = new RecordingSessionManager();

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    @Test
    void rpcExecuteWritesServerSeqHeaderAndArchivesResult() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session);

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        ApiResponse<String> response = new ApiResponse<>();
        response.setStatus(0);
        logger.onRpcExecute(stubs.gqlContext, 1000L, response, null);

        // rpc 入口：完成序写回 ApiResponse 头
        assertNotNull(response.getHeaders().get(HEADER_NOP_SERVER_SEQ));
        List<Map<String, Object>> entries = session.entriesSnapshot();
        Map<String, Object> entry = entries.get(entries.size() - 1);
        assertEquals("rpc-result", entry.get("kind"));
        assertEquals(0, entry.get("status"));
        assertEquals(response.getHeaders().get(HEADER_NOP_SERVER_SEQ), entry.get("serverSeq"));
    }

    @Test
    void graphQLExecuteArchivesResponseBean() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session);

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        GraphQLResponseBean response = new GraphQLResponseBean();
        logger.onGraphQLExecute(stubs.gqlContext, 1000L, response, null);

        assertNotNull(stubs.serverSeqHeader());
        List<Map<String, Object>> entries = session.entriesSnapshot();
        assertEquals("graphql-result", entries.get(entries.size() - 1).get("kind"));
    }

    @Test
    void noRecordingContextIsSkipped() {
        GraphQLStubs stubs = new GraphQLStubs();
        manager.create("gw-1", "u1");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        ApiResponse<String> response = new ApiResponse<>();
        logger.onRpcExecute(stubs.gqlContext, 1000L, response, null);

        assertNull(stubs.serverSeqHeader());
    }

    @Test
    void recorderFailureIsIsolated() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session);
        manager.stop(session.recordingSessionId());

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        ApiResponse<String> response = new ApiResponse<>();
        // 封存会话 append 抛状态机异常——采集点必须静默隔离，不向调用方抛出
        logger.onRpcExecute(stubs.gqlContext, 1000L, response, null);
    }
}
