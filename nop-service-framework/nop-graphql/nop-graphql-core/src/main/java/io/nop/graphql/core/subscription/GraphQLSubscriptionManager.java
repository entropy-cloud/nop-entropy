/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.graphql.core.subscription;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.message.IMessageConsumeContext;
import io.nop.api.core.message.IMessageService;
import io.nop.api.core.message.IMessageSubscription;
import io.nop.api.core.message.MessageSubscribeOptions;
import io.nop.core.lang.json.JsonTool;
import io.nop.graphql.core.ws.IWebSocketSession;
import io.nop.graphql.core.ws.WebSocketSendPump;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static io.nop.graphql.core.GraphQLErrors.*;

/**
 * Manages active GraphQL subscriptions and routes messages from IMessageService to WebSocket clients.
 *
 * <p>This manager bridges the message queue (IMessageService) with WebSocket-based GraphQL subscriptions.
 * When a data change event is published to a topic like "graphql-subscription/onUserChanged/123",
 * the manager routes it to all WebSocket clients that have subscribed to matching operations.</p>
 */
public class GraphQLSubscriptionManager {
    static final Logger LOG = LoggerFactory.getLogger(GraphQLSubscriptionManager.class);

    private static final String TOPIC_PREFIX = "graphql-subscription/";
    private static final String JSONRPC_VERSION = "2.0";

    private IMessageService messageService;
    private int maxActiveSubscriptions = 1000;

    private final Map<String, SubscriptionInfo> subscriptionsById = new ConcurrentHashMap<>();
    private final Map<String, List<SubscriptionInfo>> subscriptionsByOperation = new ConcurrentHashMap<>();

    /**
     * Per-session bounded send pumps (2.3-C8-001, plan 2498 Phase 3): pushes are drained on
     * the shared worker pool, order-preserving per session. Entries are removed when the
     * session is observed closed or a push overflows; bounded by the live session count.
     */
    private final Map<IWebSocketSession, WebSocketSendPump> sendPumps = new ConcurrentHashMap<>();
    private IMessageSubscription messageSubscription;

    public void setMessageService(IMessageService messageService) {
        this.messageService = messageService;
    }

    public void setMaxActiveSubscriptions(int maxActiveSubscriptions) {
        this.maxActiveSubscriptions = maxActiveSubscriptions;
    }

    /**
     * Subscribe to message service topics and start routing events
     */
    @PostConstruct
    public void start() {
        if (messageService != null) {
            MessageSubscribeOptions options = new MessageSubscribeOptions();
            options.setSubscribeName("graphql-subscription-manager");

            messageSubscription = messageService.subscribe(
                    TOPIC_PREFIX + "*",
                    this::onMessage,
                    options
            );
            LOG.info("nop.graphql.subscription-manager-started:topic={}", TOPIC_PREFIX + "*");
        }
    }

    /**
     * Register a new WebSocket subscription
     */
    public void registerSubscription(SubscriptionInfo subscription) {
        String operationId = subscription.getOperationId();

        if (subscriptionsById.size() >= maxActiveSubscriptions) {
            throw new NopException(ERR_GRAPHQL_SUBSCRIPTION_TOO_MANY)
                    .param(ARG_OPERATION_ID, operationId);
        }

        if (subscriptionsById.containsKey(operationId)) {
            throw new NopException(ERR_GRAPHQL_SUBSCRIPTION_DUPLICATE_OPERATION)
                    .param(ARG_OPERATION_ID, operationId);
        }

        subscriptionsById.put(operationId, subscription);
        subscriptionsByOperation
                .computeIfAbsent(subscription.getOperationName(), k -> new CopyOnWriteArrayList<>())
                .add(subscription);

        LOG.debug("nop.graphql.subscription-registered:opId={},opName={},topic={}",
                operationId, subscription.getOperationName(), subscription.getTopic());
    }

    /**
     * Unregister a WebSocket subscription
     */
    public void unregisterSubscription(String operationId) {
        SubscriptionInfo subscription = subscriptionsById.remove(operationId);
        if (subscription != null) {
            subscription.cancel();

            List<SubscriptionInfo> ops = subscriptionsByOperation.get(subscription.getOperationName());
            if (ops != null) {
                ops.remove(subscription);
                if (ops.isEmpty()) {
                    subscriptionsByOperation.remove(subscription.getOperationName());
                }
            }

            LOG.debug("nop.graphql.subscription-unregistered:opId={}", operationId);
        }
    }

    /**
     * Cancel all subscriptions for a WebSocket session
     */
    public void cancelSessionSubscriptions(IWebSocketSession session) {
        List<String> toRemove = subscriptionsById.values().stream()
                .filter(s -> s.getSession() == session)
                .map(SubscriptionInfo::getOperationId)
                .collect(Collectors.toList());

        toRemove.forEach(this::unregisterSubscription);
    }

    /**
     * Get active subscription by operation ID
     */
    public SubscriptionInfo getSubscription(String operationId) {
        return subscriptionsById.get(operationId);
    }

    /**
     * Get all subscriptions for an operation name
     */
    public List<SubscriptionInfo> getSubscriptionsByOperation(String operationName) {
        return subscriptionsByOperation.getOrDefault(operationName, List.of());
    }

    /**
     * Get all active subscriptions
     */
    public Collection<SubscriptionInfo> getAllSubscriptions() {
        return subscriptionsById.values();
    }

    /**
     * Get count of active subscriptions
     */
    public int getActiveSubscriptionCount() {
        return subscriptionsById.size();
    }

    /**
     * Handle incoming message from IMessageService
     */
    protected Object onMessage(String topic, Object message, IMessageConsumeContext context) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("nop.graphql.subscription-message-received:topic={}", topic);
        }

        List<SubscriptionInfo> matchedSubscriptions = findMatchingSubscriptions(topic);
        if (matchedSubscriptions.isEmpty())
            return null;

        // 传递原始message对象，仅在sendMessage处序列化一次：
        // 先stringify再parse+stringify会把大消息的编解码成本放大3倍
        for (SubscriptionInfo subscription : matchedSubscriptions) {
            try {
                pushToClient(subscription, topic, message);
            } catch (Exception e) {
                LOG.warn("nop.graphql.subscription-push-fail:opId={},topic={}",
                        subscription.getOperationId(), topic, e);
            }
        }

        return null;
    }

    /**
     * Find subscriptions matching the given topic
     */
    protected List<SubscriptionInfo> findMatchingSubscriptions(String topic) {
        return subscriptionsById.values().stream()
                .filter(s -> s.matchesTopic(topic))
                .collect(Collectors.toList());
    }

    /**
     * Push message to WebSocket client using JSON-RPC format
     *
     * <p>2.3-C8-001 (plan 2498 Phase 3): the blocking send is offloaded into a per-session
     * bounded send pump draining on the shared worker pool, so a slow client can no longer
     * block the message-distribution/publisher thread. Overflow disconnects the session and
     * unregisters its subscription instead of back-pressuring shared platform carriers.
     */
    protected void pushToClient(SubscriptionInfo subscription, String topic, Object message) {
        IWebSocketSession session = subscription.getSession();
        if (session == null || session.isClosed()) {
<<<<<<< HEAD
            // A3（plan 2573，2026-11-14 独立评审）：session==null 分支不得进入
            // sendPumps.remove(null)——ConcurrentHashMap 的 null 键直接 NPE，沿消息分发线程上抛
            // 中断本 topic 后续推送；null 会话只需注销订阅
=======
            // CHM.remove(null) throws NPE — skip pump cleanup when session was never assigned
>>>>>>> e213941c25 (fix(merge-review): R1 全量分片审查（13 独立子代理，0B/14M/40+minor）→ 4 聚类修复子代理 14 项 Major 全部核实为真实缺陷并修复 + R2 共识轮复审 16 项全 PASS（agent_dd9f0f58）——Kafka restoredOffsets ConcurrentSkipListMap+drain 不复活 running+probe 独立 transactionalId/CachingTableLookup 调度环容错/AbstractTransaction COMMITTING 卡死修复+rollback 语义码/WfEngine and-join reject 二次门/ShardAlgorithms interval 锚定同源/CheckpointJournal 字节超限排空修复/TeamTaskFlowOrchestrator drain 观测+currentRun per-run 化/DslToolImpl 路径围栏两面/SandboxProcessCleanup CharsetDecoder 跨 chunk/JobLedgerCleaner 排序 asc/IncrementalJobManager 冲突五段式收口/LettucePubSub stopped 门/GraphQLSubscriptionManager null NPE/ChatServiceImpl offer 自旋/Feishu client 惰性重建；新增回归钉 8+（含 修复前红 推演留证）；受影响模块逐模块全绿)
            if (session != null)
                sendPumps.remove(session);
            unregisterSubscription(subscription.getOperationId());
            return;
        }

        // Build JSON-RPC response format (same as JsonRpcWebSocketHandler).
        // Serialize once on the caller thread (pure CPU); only the blocking socket write is offloaded.
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", JSONRPC_VERSION);
        response.put("id", subscription.getOperationId());
        response.put("result", message);
        String text = JsonTool.stringify(response);

        WebSocketSendPump pump = sendPumps.computeIfAbsent(session,
                s -> new WebSocketSendPump(s, WebSocketSendPump.DEFAULT_CAPACITY));
        boolean submitted = pump.submit(() -> {
            try {
                session.sendMessage(text);
            } catch (Exception e) {
                LOG.warn("nop.graphql.subscription-push-fail:opId={},topic={}",
                        subscription.getOperationId(), topic, e);
            }
        });
        if (!submitted) {
            // session closed or send buffer overflowed (session disconnected by the pump)
            sendPumps.remove(session);
            unregisterSubscription(subscription.getOperationId());
        }
    }

    /**
     * Build topic name for publishing subscription events
     */
    public static String buildTopic(String operationName, String id) {
        return TOPIC_PREFIX + operationName + "/" + id;
    }

    /**
     * Build topic pattern for subscribing to all events for an operation
     */
    public static String buildTopicPattern(String operationName) {
        return TOPIC_PREFIX + operationName + "/*";
    }

    /**
     * Parse operation name from topic
     */
    public static String parseOperationName(String topic) {
        if (topic == null || !topic.startsWith(TOPIC_PREFIX)) {
            return null;
        }
        String suffix = topic.substring(TOPIC_PREFIX.length());
        int slashIndex = suffix.indexOf('/');
        if (slashIndex > 0) {
            return suffix.substring(0, slashIndex);
        }
        return suffix;
    }

    /**
     * Parse entity ID from topic
     */
    public static String parseEntityId(String topic) {
        if (topic == null || !topic.startsWith(TOPIC_PREFIX)) {
            return null;
        }
        String suffix = topic.substring(TOPIC_PREFIX.length());
        int slashIndex = suffix.indexOf('/');
        if (slashIndex > 0 && slashIndex < suffix.length() - 1) {
            return suffix.substring(slashIndex + 1);
        }
        return null;
    }

    @PreDestroy
    public void destroy() {
        if (messageSubscription != null) {
            try {
                messageSubscription.cancel();
            } catch (Exception e) {
                LOG.error("nop.graphql.subscription-manager-cancel-fail", e);
            }
            messageSubscription = null;
        }

        subscriptionsById.values().forEach(SubscriptionInfo::cancel);
        subscriptionsById.clear();
        subscriptionsByOperation.clear();
        sendPumps.clear();

        LOG.info("nop.graphql.subscription-manager-destroyed");
    }
}
