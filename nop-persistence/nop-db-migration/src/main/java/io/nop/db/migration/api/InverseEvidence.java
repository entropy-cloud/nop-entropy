/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The kind of evidence a generator needs but does not have (plan D1/D3).
 *
 * <p>A typed rejection names exactly one of these instead of a vague "can not invert":
 * the operator can see which source would unblock the position. The design source
 * hierarchy is fixed by design 02 §七: data rows only from the ORM runtime, column types
 * only from {@code IDataSetMeta}, column details and index/view/foreign-key definitions
 * only from the schema metadata SPI.</p>
 */
public enum InverseEvidence {
    /** The captured STRUCTURE before-image (old nullable/default/size/comment/type/...). */
    BEFORE_IMAGE_STRUCTURE,
    /** The captured DATA before-image (old row values). */
    BEFORE_IMAGE_DATA,
    /** An ORM runtime with the entity mapping of the changed table. */
    ORM_MODEL,
    /** The schema metadata SPI for index / view / foreign-key / column details. */
    SCHEMA_META_PROVIDER,
    /** The forward change itself carries every value the inverse needs. */
    FORWARD_PROPERTIES
}
