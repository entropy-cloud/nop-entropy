package io.nop.code.dao;

@SuppressWarnings({"PMD","java:S116"})
public interface _NopCodeDaoConstants {
    
    /**
     * 符号类型: 类 
     */
    String SYMBOL_KIND_CLASS = "10";
                    
    /**
     * 符号类型: 接口 
     */
    String SYMBOL_KIND_INTERFACE = "20";
                    
    /**
     * 符号类型: 枚举 
     */
    String SYMBOL_KIND_ENUM = "30";
                    
    /**
     * 符号类型: 注解类型 
     */
    String SYMBOL_KIND_ANNOTATION_TYPE = "40";
                    
    /**
     * 符号类型: 类型别名 
     */
    String SYMBOL_KIND_TYPE_ALIAS = "45";
                    
    /**
     * 符号类型: Mixin 
     */
    String SYMBOL_KIND_MIXIN = "46";
                    
    /**
     * 符号类型: 装饰器 
     */
    String SYMBOL_KIND_DECORATOR = "47";
                    
    /**
     * 符号类型: 方法 
     */
    String SYMBOL_KIND_METHOD = "50";
                    
    /**
     * 符号类型: 函数 
     */
    String SYMBOL_KIND_FUNCTION = "55";
                    
    /**
     * 符号类型: 构造器 
     */
    String SYMBOL_KIND_CONSTRUCTOR = "60";
                    
    /**
     * 符号类型: 字段 
     */
    String SYMBOL_KIND_FIELD = "70";
                    
    /**
     * 符号类型: 常量 
     */
    String SYMBOL_KIND_CONSTANT = "80";
                    
    /**
     * 符号类型: 命名空间 
     */
    String SYMBOL_KIND_NAMESPACE = "90";
                    
    /**
     * 符号类型: 参数 
     */
    String SYMBOL_KIND_PARAMETER = "95";
                    
    /**
     * 符号类型: 局部变量 
     */
    String SYMBOL_KIND_LOCAL_VARIABLE = "96";
                    
    /**
     * 符号类型: 类型参数 
     */
    String SYMBOL_KIND_TYPE_PARAMETER = "97";
                    
    /**
     * 符号类型: 导入 
     */
    String SYMBOL_KIND_IMPORT = "98";
                    
    /**
     * 符号类型: 路由 
     */
    String SYMBOL_KIND_ROUTE = "100";
                    
    /**
     * 符号类型: 资源 
     */
    String SYMBOL_KIND_RESOURCE = "101";
                    
    /**
     * 符号类型: 页面模型 
     */
    String SYMBOL_KIND_XDSL_VIEW = "102";
                    
    /**
     * 符号类型: 业务模型 
     */
    String SYMBOL_KIND_XDSL_BIZ = "103";
                    
    /**
     * 符号类型: 实体元模型 
     */
    String SYMBOL_KIND_XDSL_META = "104";
                    
    /**
     * 符号类型: ORM实体 
     */
    String SYMBOL_KIND_ORM_ENTITY = "105";
                    
    /**
     * 符号类型: ORM字段 
     */
    String SYMBOL_KIND_ORM_FIELD = "106";
                    
    /**
     * 符号类型: Flux页面 
     */
    String SYMBOL_KIND_FLUX_PAGE = "107";
                    
    /**
     * 符号类型: 标签库标签 
     */
    String SYMBOL_KIND_XLIB_TAG = "108";
                    
    /**
     * 符号类型: 业务方法 
     */
    String SYMBOL_KIND_BIZ_METHOD = "109";
                    
    /**
     * 符号类型: 外部节点 
     */
    String SYMBOL_KIND_EXTERNAL_NODE = "110";
                    
    /**
     * 符号类型: 逻辑属性 
     */
    String SYMBOL_KIND_PROPERTY = "111";
                    
    /**
     * 符号类型: 配置变量 
     */
    String SYMBOL_KIND_CONFIG_VAR = "112";
                    
    /**
     * 访问修饰符: 公开 
     */
    String ACCESS_MODIFIER_PUBLIC = "10";
                    
    /**
     * 访问修饰符: 受保护 
     */
    String ACCESS_MODIFIER_PROTECTED = "20";
                    
    /**
     * 访问修饰符: 私有 
     */
    String ACCESS_MODIFIER_PRIVATE = "30";
                    
    /**
     * 访问修饰符: 包私有 
     */
    String ACCESS_MODIFIER_PACKAGE_PRIVATE = "40";
                    
    /**
     * 访问修饰符: 内部 
     */
    String ACCESS_MODIFIER_INTERNAL = "41";
                    
    /**
     * 访问修饰符: 无修饰符 
     */
    String ACCESS_MODIFIER_NO_MODIFIER = "50";
                    
    /**
     * 引用类型: 读取（档位见 metadata.usage:v1.readDegree） 
     */
    String REFERENCE_KIND_READ = "10";
                    
    /**
     * 引用类型: 写入（原因见 metadata.usage:v1.writeReason） 
     */
    String REFERENCE_KIND_WRITE = "20";
                    
    /**
     * 引用类型: 调用 
     */
    String REFERENCE_KIND_CALL = "30";
                    
    /**
     * 引用类型: 类型引用 
     */
    String REFERENCE_KIND_TYPE_REFERENCE = "40";
                    
    /**
     * 引用类型: 继承 
     */
    String REFERENCE_KIND_EXTENDS = "50";
                    
    /**
     * 引用类型: 实现 
     */
    String REFERENCE_KIND_IMPLEMENTS = "60";
                    
    /**
     * 引用类型: 注解 
     */
    String REFERENCE_KIND_ANNOTATES = "70";
                    
    /**
     * 引用类型: 导入 
     */
    String REFERENCE_KIND_IMPORTS = "80";
                    
    /**
     * 引用类型: 重写 
     */
    String REFERENCE_KIND_OVERRIDES = "90";
                    
    /**
     * 引用类型: 变量类型 
     */
    String REFERENCE_KIND_TYPE_OF = "100";
                    
    /**
     * 引用类型: 实例化 
     */
    String REFERENCE_KIND_INSTANTIATES = "110";
                    
    /**
     * 引用类型: 被测试 
     */
    String REFERENCE_KIND_TESTED_BY = "120";
                    
    /**
     * 引用类型: 引用 
     */
    String REFERENCE_KIND_REFERENCES = "130";
                    
    /**
     * 引用类型: 返回类型 
     */
    String REFERENCE_KIND_RETURNS = "140";
                    
    /**
     * 引用类型: 路由跳转 
     */
    String REFERENCE_KIND_NAVIGATES = "150";
                    
    /**
     * 未解析引用状态: 待重解析 
     */
    String UNRESOLVED_REF_STATUS_PENDING = "10";
                    
    /**
     * 未解析引用状态: 已解析 
     */
    String UNRESOLVED_REF_STATUS_RESOLVED = "20";
                    
    /**
     * 未解析引用状态: 已放弃 
     */
    String UNRESOLVED_REF_STATUS_DROPPED = "30";
                    
    /**
     * 数据流类型: 赋值 
     */
    String DATAFLOW_KIND_ASSIGN = "10";
                    
    /**
     * 数据流类型: 参数传递 
     */
    String DATAFLOW_KIND_PARAMETER = "20";
                    
    /**
     * 数据流类型: 返回 
     */
    String DATAFLOW_KIND_RETURN = "30";
                    
    /**
     * 数据流类型: 字段访问 
     */
    String DATAFLOW_KIND_FIELD_ACCESS = "40";
                    
    /**
     * 定义点类型: 字面量 
     */
    String DEF_SITE_KIND_LITERAL = "10";
                    
    /**
     * 定义点类型: 参数 
     */
    String DEF_SITE_KIND_PARAMETER = "20";
                    
    /**
     * 定义点类型: 字段 
     */
    String DEF_SITE_KIND_FIELD = "30";
                    
    /**
     * 定义点类型: 局部变量 
     */
    String DEF_SITE_KIND_LOCAL = "40";
                    
    /**
     * 索引状态: 已创建 
     */
    String INDEX_STATUS_CREATED = "10";
                    
    /**
     * 索引状态: 索引中 
     */
    String INDEX_STATUS_INDEXING = "20";
                    
    /**
     * 索引状态: 就绪 
     */
    String INDEX_STATUS_READY = "30";
                    
    /**
     * 索引状态: 错误 
     */
    String INDEX_STATUS_ERROR = "40";
                    
    /**
     * 索引状态: 已完成 
     */
    String INDEX_STATUS_COMPLETED = "50";
                    
    /**
     * 索引状态: 已检测 
     */
    String INDEX_STATUS_DETECTED = "60";
                    
    /**
     * 编程语言: Java 
     */
    String LANGUAGE_JAVA = "10";
                    
    /**
     * 编程语言: Python 
     */
    String LANGUAGE_PYTHON = "20";
                    
    /**
     * 编程语言: TypeScript 
     */
    String LANGUAGE_TYPESCRIPT = "30";
                    
    /**
     * 编程语言: JavaScript 
     */
    String LANGUAGE_JAVASCRIPT = "40";
                    
    /**
     * 编程语言: Go 
     */
    String LANGUAGE_GO = "50";
                    
    /**
     * 编程语言: Rust 
     */
    String LANGUAGE_RUST = "60";
                    
    /**
     * 编程语言: C# 
     */
    String LANGUAGE_CSHARP = "70";
                    
    /**
     * 调用类型: 构造函数调用 
     */
    String CALL_TYPE_CONSTRUCTOR = "10";
                    
    /**
     * 继承关系类型: 继承 
     */
    String RELATION_TYPE_EXTENDS = "10";
                    
    /**
     * 继承关系类型: 实现 
     */
    String RELATION_TYPE_IMPLEMENTS = "20";
                    
    /**
     * 继承关系类型: 混入 
     */
    String RELATION_TYPE_MIXIN = "30";
                    
    /**
     * 资源依赖边类型: Delta覆盖 
     */
    String EDGE_TYPE_DELTA_OVERRIDE = "10";
                    
    /**
     * 资源依赖边类型: 差量继承 
     */
    String EDGE_TYPE_X_EXTENDS = "20";
                    
    /**
     * 资源依赖边类型: 包含引用 
     */
    String EDGE_TYPE_INCLUDE = "30";
                    
    /**
     * 资源依赖边类型: 导入引用 
     */
    String EDGE_TYPE_IMPORT = "40";
                    
    /**
     * 资源依赖边类型: 业务引用 
     */
    String EDGE_TYPE_BIZ_REF = "50";
                    
    /**
     * 资源依赖边类型: ORM字段引用 
     */
    String EDGE_TYPE_ORM_REF = "60";
                    
    /**
     * 资源依赖边类型: 加载依赖 
     */
    String EDGE_TYPE_LOADER_REF = "70";
                    
    /**
     * 资源依赖边类型: 模块依赖 
     */
    String EDGE_TYPE_MODULE_DEPENDS = "80";
                    
    /**
     * 资源依赖边类型: 过程流 
     */
    String EDGE_TYPE_FLOW = "90";
                    
    /**
     * 语义关系类型: 语义相似 
     */
    String SEMANTIC_RELATION_TYPE_SEMANTICALLY_SIMILAR_TO = "10";
                    
    /**
     * 语义关系类型: 概念相关 
     */
    String SEMANTIC_RELATION_TYPE_CONCEPTUALLY_RELATED_TO = "20";
                    
    /**
     * 语义关系类型: 解决同一问题 
     */
    String SEMANTIC_RELATION_TYPE_SOLVES_SAME_PROBLEM = "30";
                    
    /**
     * 语义关系类型: 实现模式 
     */
    String SEMANTIC_RELATION_TYPE_IMPLEMENTS_PATTERN = "40";
                    
    /**
     * 语义关系类型: 替代方案 
     */
    String SEMANTIC_RELATION_TYPE_ALTERNATIVE_OF = "50";
                    
    /**
     * 语义关系类型: 被文档记录 
     */
    String SEMANTIC_RELATION_TYPE_DOCUMENTED_BY = "60";
                    
    /**
     * 语义关系类型: 原因说明 
     */
    String SEMANTIC_RELATION_TYPE_RATIONALE_FOR = "70";
                    
    /**
     * 语义关系类型: 跨语言对等 
     */
    String SEMANTIC_RELATION_TYPE_CROSS_LANGUAGE_PEER = "80";
                    
    /**
     * 语义关系类型: 属性引用 
     */
    String SEMANTIC_RELATION_TYPE_REFERENCES_PROPERTY = "90";
                    
    /**
     * 图度量类型: 社区归属 
     */
    String METRIC_TYPE_COMMUNITY = "10";
                    
    /**
     * 图度量类型: 介数中心性 
     */
    String METRIC_TYPE_BETWEENNESS = "20";
                    
    /**
     * 图度量类型: PageRank 
     */
    String METRIC_TYPE_PAGE_RANK = "30";
                    
    /**
     * 图度量类型: 入口点评分 
     */
    String METRIC_TYPE_ENTRY_POINT = "40";
                    
    /**
     * 图度量类型: 枢纽度数 
     */
    String METRIC_TYPE_HUB = "50";
                    
    /**
     * 图度量类型: 社区信息 
     */
    String METRIC_TYPE_COMMUNITY_INFO = "60";
                    
    /**
     * 图度量类型: 图汇总 
     */
    String METRIC_TYPE_GRAPH_SUMMARY = "70";
                    
}
