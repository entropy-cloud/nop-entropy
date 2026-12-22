/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Consumption contract of the before-image evidence used by a compensation (plan D10,
 * design 02 §七).
 *
 * <p>Capture, storage, retention and the {@code capture-before-image} policy belong to WI11.
 * This work item only consumes: the compensator asks by the forward change's ledger identity
 * and receives a three-valued {@link BeforeImage}. Implementations must:</p>
 *
 * <ul>
 *   <li>never return {@code null} (a missing answer is a typed failure of the provider);</li>
 *   <li>never read the current database to reconstruct an image: only what was captured at
 *       apply time may be returned;</li>
 *   <li>never log, include in an exception message or expose in a metric the image content
 *       (it may contain sensitive data).</li>
 * </ul>
 *
 * <p>The production default provider of this work item reports the store as unavailable, so a
 * {@code CONDITIONAL} change is not automatically compensated before WI11.</p>
 */
public interface IBeforeImageProvider {

    /**
     * Looks up the before-image of one forward change.
     *
     * @param key         the forward change's ledger identity
     * @param requirement what the handler declared it needs
     * @return a non-null three-valued answer
     */
    BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement);
}
