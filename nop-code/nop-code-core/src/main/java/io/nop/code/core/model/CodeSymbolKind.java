package io.nop.code.core.model;

/**
 * 代码符号类型枚举
 */
public enum CodeSymbolKind {
    CLASS(10, "类"),
    INTERFACE(20, "接口"),
    ENUM(30, "枚举"),
    ANNOTATION_TYPE(40, "注解类型"),
    TYPE_ALIAS(45, "类型别名"),
    MIXIN(46, "Mixin"),
    DECORATOR(47, "装饰器"),
    METHOD(50, "方法"),
    FUNCTION(55, "函数"),
    CONSTRUCTOR(60, "构造器"),
    FIELD(70, "字段"),
    CONSTANT(80, "常量"),
    NAMESPACE(90, "命名空间"),
    PARAMETER(95, "参数"),
    LOCAL_VARIABLE(96, "局部变量"),
    TYPE_PARAMETER(97, "类型参数"),
    IMPORT(98, "导入"),
    ROUTE(100, "路由"),
    // WI4（roadmap deep-analysis）：平台模型符号（设计 §3.1，kind 以 name() 持久化）
    RESOURCE(101, "资源"),
    XDSL_VIEW(102, "页面模型"),
    XDSL_BIZ(103, "业务模型"),
    XDSL_META(104, "实体元模型"),
    ORM_ENTITY(105, "ORM实体"),
    ORM_FIELD(106, "ORM字段"),
    FLUX_PAGE(107, "Flux页面"),
    XLIB_TAG(108, "标签库标签"),
    BIZ_METHOD(109, "业务方法"),
    // WI16（plan 2641）：外部 analysis store 节点（合成 store 文件下的外部符号）
    EXTERNAL_NODE(110, "外部节点"),
    // N10.1（plan 37）：code-semantics propertyMapping 归一出的逻辑属性符号
    // （accessor get/set/is 与属性 xxx 归一为同一 PROPERTY 符号，设计 §结论 1）
    PROPERTY(111, "逻辑属性"),
    // Plan 45（使用面分析）：配置变量符号——键名即身份（qualifiedName=规范化配置键），
    // 声明来自 Configs varRef / beans.xml @cfg: / 配置文件键（设计 §3.5）
    CONFIG_VAR(112, "配置变量");

    private final int value;
    private final String label;

    CodeSymbolKind(int value, String label) {
        this.value = value;
        this.label = label;
    }

    public int getValue() {
        return value;
    }

    public String getLabel() {
        return label;
    }

    public static boolean isTypeKind(CodeSymbolKind kind) {
        return kind == CLASS || kind == INTERFACE || kind == ENUM || kind == ANNOTATION_TYPE;
    }
}
