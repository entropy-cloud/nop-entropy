
package io.nop.ai.biz;

import io.nop.orm.biz.ICrudBiz;

import io.nop.ai.dao.entity.NopAiKnowledge;

/**
 * @deprecated 平台 KB 产品面已废弃；公司业务文档知识库归 {@code nop-app-kms} 所有。
 *             边界权威见 {@code ai-dev/design/nop-ai/05-kb-boundary-and-deprecation.md}。
 *             使用普通 {@code @Deprecated}（不带 forRemoval）：生成类按类型引用相关实体，
 *             forRemoval 会在不可手改的生成文件上产生 [removal] 编译警告。
 */
@Deprecated
public interface INopAiKnowledgeBiz extends ICrudBiz<NopAiKnowledge>{

}
