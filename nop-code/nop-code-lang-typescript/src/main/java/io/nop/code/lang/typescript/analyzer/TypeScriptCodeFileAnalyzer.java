package io.nop.code.lang.typescript.analyzer;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.nop.treesitter.compat.TSNode;
import io.nop.treesitter.compat.TSParser;
import io.nop.treesitter.compat.TSTree;
import io.nop.treesitter.compat.TreeSitterLanguage;
import io.nop.treesitter.compat.TreeSitterTypescript;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.analyzer.ICodeFileAnalyzer;
import io.nop.code.core.identity.JvmNames;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.identity.SymbolKey;
import io.nop.code.core.identity.SymbolKeyBuilder;
import io.nop.code.core.model.CodeAccessModifier;
import io.nop.code.core.model.CodeAnnotationUsage;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeInheritance;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeMethodCall;
import io.nop.code.core.model.CodeRelationType;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.model.CodeDataFlow;
import io.nop.code.core.model.CodeUsage;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.model.EdgeProvenance;
/**
 * TypeScript/TSX 文件分析器
 * 使用 nop-treesitter 纯 Java 运行时（typescript 语法 blob）解析源代码，提取符号信息、继承关系和装饰器。
 * <p>
 * TreeSitterTypescript 同时处理 .ts 和 .tsx 文件。
 */
public class TypeScriptCodeFileAnalyzer implements ICodeFileAnalyzer {

    private static final Logger LOG = LoggerFactory.getLogger(TypeScriptCodeFileAnalyzer.class);

    private static final TreeSitterLanguage TS_LANGUAGE = new TreeSitterTypescript();

    private static final List<String> EXTENSIONS = Arrays.asList(".ts", ".tsx");

    @Override
    public CodeLanguage getLanguage() {
        return CodeLanguage.TYPESCRIPT;
    }

    @Override
    public List<String> getFileExtensions() {
        return EXTENSIONS;
    }

    @Override
    public CodeFileAnalysisResult analyze(CodeAnalysisContext context) {
        String filePath = context.getFilePath();
        String sourceCode = context.getSourceCode();
        String indexId = context.getIndexId();
        if (sourceCode == null || sourceCode.isBlank()) {
            return null;
        }

        TSParser parser = new TSParser();
        parser.setLanguage(TS_LANGUAGE);

        TSTree tree = parser.parseString(null, sourceCode);
        if (tree == null) {
            return null;
        }

        TSNode root = tree.getRootNode();
        if (root.isNull()) {
            return null;
        }

        CodeFileAnalysisResult result = new CodeFileAnalysisResult();
        result.setFilePath(filePath);
        result.setSourceCode(sourceCode);
        result.setLineCount(countLines(sourceCode));
        result.setLanguage(CodeLanguage.TYPESCRIPT);

        byte[] sourceBytes = sourceCode.getBytes(StandardCharsets.UTF_8);
        String qualifiedPrefix = buildQualifiedPrefix(filePath);
        Map<String, Integer> keyOccurrences = new HashMap<>();

        walkNode(root, sourceCode, sourceBytes, result, qualifiedPrefix, null, indexId, keyOccurrences);

        // N5.1: collect import statements (whole-statement text, consumed by
        // TypeScriptImportResolver) and build the local-name → module-prefix map.
        Map<String, String[]> importBindingsByLocalName = collectImports(root, sourceBytes, filePath, result);

        // N5.1: post-walk second pass — calls were produced during the walk, so the callee
        // qualified-name candidates can only be resolved once ALL symbols are known.
        resolveCallCandidates(result, importBindingsByLocalName);

        tree = null;
        return result;
    }

    @Override
    public CodeFileAnalysisResult analyze(String filePath, String sourceCode) {
        return analyze(CodeAnalysisContext.of(filePath, sourceCode));
    }

    private void walkNode(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                          String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                          Map<String, Integer> keyOccurrences) {
        if (node.isNull()) {
            return;
        }

        String type = node.getType();
        int childCount = node.getChildCount();

        switch (type) {
            case "class_declaration":
                handleClassDeclaration(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            case "interface_declaration":
                handleInterfaceDeclaration(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            case "enum_declaration":
                handleEnumDeclaration(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            case "function_declaration":
                handleFunctionDeclaration(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            case "method_definition":
                handleMethodDefinition(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            case "method_signature":
                handleMethodSignature(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            case "public_field_definition":
            case "property_signature":
            case "property_declaration":
                handleProperty(node, source, sourceBytes, result, qualifiedPrefix, parentSymbol,
                        indexId, keyOccurrences);
                return;
            default:
                break;
        }

        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getChild(i);
            walkNode(child, source, sourceBytes, result, qualifiedPrefix, parentSymbol, indexId, keyOccurrences);
        }
    }

    private void handleClassDeclaration(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                        String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                        Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setKind(CodeSymbolKind.CLASS);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));
        symbol.setAbstractFlag(hasModifier(node, "abstract"));

        setLineInfo(symbol, node);

        String qualifiedName = qualifiedPrefix + "." + name;
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, CodeSymbolKind.CLASS,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, Collections.emptyList());

        if (parentSymbol != null) {
            symbol.setParentId(parentSymbol.getId());
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        }

        result.getSymbols().add(symbol);

        processHeritageClauses(node, source, sourceBytes, result, symbol);
        processDecorators(node, source, sourceBytes, result, symbol);

        TSNode body = node.getChildByFieldName("body");
        if (!body.isNull()) {
            walkChildren(body, source, sourceBytes, result, qualifiedPrefix, symbol, indexId, keyOccurrences);
        }
    }

    private void handleInterfaceDeclaration(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                            String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                            Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setKind(CodeSymbolKind.INTERFACE);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));

        setLineInfo(symbol, node);

        String qualifiedName = qualifiedPrefix + "." + name;
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, CodeSymbolKind.INTERFACE,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, Collections.emptyList());

        if (parentSymbol != null) {
            symbol.setParentId(parentSymbol.getId());
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        }

        result.getSymbols().add(symbol);

        processHeritageClauses(node, source, sourceBytes, result, symbol);
        processDecorators(node, source, sourceBytes, result, symbol);

        TSNode body = node.getChildByFieldName("body");
        if (!body.isNull()) {
            walkChildren(body, source, sourceBytes, result, qualifiedPrefix, symbol, indexId, keyOccurrences);
        }
    }

    private void handleEnumDeclaration(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                       String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                       Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setKind(CodeSymbolKind.ENUM);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));

        setLineInfo(symbol, node);

        String qualifiedName = qualifiedPrefix + "." + name;
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, CodeSymbolKind.ENUM,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, Collections.emptyList());

        if (parentSymbol != null) {
            symbol.setParentId(parentSymbol.getId());
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        }

        result.getSymbols().add(symbol);

        processDecorators(node, source, sourceBytes, result, symbol);
    }

    private void handleFunctionDeclaration(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                           String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                           Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        CodeSymbolKind kind = parentSymbol != null && isTypeSymbol(parentSymbol)
                ? CodeSymbolKind.METHOD : CodeSymbolKind.FUNCTION;
        symbol.setKind(kind);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));
        symbol.setAsyncFlag(hasModifier(node, "async"));

        setLineInfo(symbol, node);

        String qualifiedName;
        if (parentSymbol != null) {
            qualifiedName = parentSymbol.getQualifiedName() + "." + name;
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        } else {
            qualifiedName = qualifiedPrefix + "." + name;
        }
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, kind,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, getParameterTypes(node, sourceBytes));
        enrichCallableSymbol(node, source, sourceBytes, result, symbol);

        result.getSymbols().add(symbol);

        processDecorators(node, source, sourceBytes, result, symbol);
        walkNodeForCalls(node, source, sourceBytes, symbol, result);
        collectDataFlows(node, sourceBytes, symbol, result);
    }

    private void handleMethodDefinition(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                        String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                        Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        CodeSymbolKind kind = CodeSymbolKind.METHOD;
        symbol.setKind(kind);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));
        symbol.setAsyncFlag(hasModifier(node, "async"));
        symbol.setStaticFlag(hasModifier(node, "static"));
        symbol.setAbstractFlag(hasModifier(node, "abstract"));

        setLineInfo(symbol, node);

        String qualifiedName;
        if (parentSymbol != null) {
            qualifiedName = parentSymbol.getQualifiedName() + "." + name;
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        } else {
            qualifiedName = qualifiedPrefix + "." + name;
        }
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, kind,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, getParameterTypes(node, sourceBytes));
        enrichCallableSymbol(node, source, sourceBytes, result, symbol);

        result.getSymbols().add(symbol);

        processDecorators(node, source, sourceBytes, result, symbol);
        walkNodeForCalls(node, source, sourceBytes, symbol, result);
        collectDataFlows(node, sourceBytes, symbol, result);
    }

    private void handleMethodSignature(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                        String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                        Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        CodeSymbolKind kind = CodeSymbolKind.METHOD;
        symbol.setKind(kind);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));

        setLineInfo(symbol, node);

        String qualifiedName;
        if (parentSymbol != null) {
            qualifiedName = parentSymbol.getQualifiedName() + "." + name;
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        } else {
            qualifiedName = qualifiedPrefix + "." + name;
        }
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, kind,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, getParameterTypes(node, sourceBytes));
        enrichCallableSymbol(node, source, sourceBytes, result, symbol);

        result.getSymbols().add(symbol);
    }

    private void handleProperty(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                                Map<String, Integer> keyOccurrences) {
        CodeSymbol symbol = new CodeSymbol();
        CodeSymbolKind kind = CodeSymbolKind.FIELD;
        symbol.setKind(kind);
        String name = getName(node, source, sourceBytes);
        symbol.setName(name);
        symbol.setAccessModifier(getAccessModifier(node, source, sourceBytes));
        symbol.setStaticFlag(hasModifier(node, "static"));
        symbol.setReadonlyFlag(hasModifier(node, "readonly"));

        setLineInfo(symbol, node);

        TSNode typeNode = node.getChildByFieldName("type");
        if (!typeNode.isNull()) {
            String fieldTypeName = getNodeText(typeNode, sourceBytes);
            symbol.setFieldType(fieldTypeName);
            symbol.setRawFieldType(extractRawType(fieldTypeName));
        }

        String qualifiedName;
        if (parentSymbol != null) {
            qualifiedName = parentSymbol.getQualifiedName() + "." + name;
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        } else {
            qualifiedName = qualifiedPrefix + "." + name;
        }
        symbol.setQualifiedName(qualifiedName);
        assignSymbolId(symbol, indexId, keyOccurrences, kind,
                declaringTypeFqn(parentSymbol, qualifiedPrefix), name, Collections.emptyList());

        result.getSymbols().add(symbol);
    }

    private void processHeritageClauses(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                        CodeSymbol ownerSymbol) {
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getChild(i);
            String childType = child.getType();

            if ("class_heritage".equals(childType)) {
                processClassHeritage(child, source, sourceBytes, result, ownerSymbol);
            } else if ("extends_clause".equals(childType)) {
                addHeritage(child, source, sourceBytes, result, ownerSymbol, CodeRelationType.EXTENDS);
            } else if ("implements_clause".equals(childType)) {
                addHeritage(child, source, sourceBytes, result, ownerSymbol, CodeRelationType.IMPLEMENTS);
            }
        }
    }

    private void processClassHeritage(TSNode heritageNode, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                      CodeSymbol ownerSymbol) {
        int count = heritageNode.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = heritageNode.getChild(i);
            String childType = child.getType();

            if ("extends_clause".equals(childType)) {
                addHeritage(child, source, sourceBytes, result, ownerSymbol, CodeRelationType.EXTENDS);
            } else if ("implements_clause".equals(childType)) {
                addHeritage(child, source, sourceBytes, result, ownerSymbol, CodeRelationType.IMPLEMENTS);
            }
        }
    }

    private void addHeritage(TSNode clauseNode, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                             CodeSymbol ownerSymbol, CodeRelationType relationType) {
        int count = clauseNode.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = clauseNode.getChild(i);
            if (!child.isNamed()) continue;

            String superTypeName = extractTypeName(child, sourceBytes);
            if (superTypeName != null && !superTypeName.isEmpty()) {
                CodeInheritance inheritance = new CodeInheritance();
                inheritance.setId(UUID.randomUUID().toString());
                inheritance.setSubTypeId(ownerSymbol.getId());
                inheritance.setSuperTypeQualifiedName(superTypeName);
                inheritance.setRelationType(relationType);
                inheritance.setProvenance(EdgeProvenance.AST_EXTRACTION);
                result.getInheritances().add(inheritance);
            }
        }
    }

    private String extractTypeName(TSNode typeNode, byte[] sourceBytes) {
        String nodeType = typeNode.getType();
        switch (nodeType) {
            case "type_identifier":
                return getNodeText(typeNode, sourceBytes);
            case "generic_type":
            case "nested_type_identifier": {
                TSNode nameNode = typeNode.getChildByFieldName("name");
                if (!nameNode.isNull()) {
                    return getNodeText(nameNode, sourceBytes);
                }
                int count = typeNode.getChildCount();
                for (int i = 0; i < count; i++) {
                    TSNode child = typeNode.getChild(i);
                    if (child.isNamed()) {
                        return getNodeText(child, sourceBytes);
                    }
                }
                return getNodeText(typeNode, sourceBytes);
            }
            default:
                return getNodeText(typeNode, sourceBytes);
        }
    }

    private void processDecorators(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                   CodeSymbol ownerSymbol) {
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getChild(i);
            if ("decorator".equals(child.getType())) {
                addDecoratorUsage(child, sourceBytes, result, ownerSymbol);
            }
        }

        TSNode parent = node.getParent();
        if (!parent.isNull()) {
            int nodeStartByte = node.getStartByte();
            int parentCount = parent.getChildCount();
            for (int i = 0; i < parentCount; i++) {
                TSNode sibling = parent.getChild(i);
                if ("decorator".equals(sibling.getType()) && sibling.getEndByte() <= nodeStartByte) {
                    addDecoratorUsage(sibling, sourceBytes, result, ownerSymbol);
                }
            }
        }
    }

    private void addDecoratorUsage(TSNode decoratorNode, byte[] sourceBytes, CodeFileAnalysisResult result,
                                    CodeSymbol ownerSymbol) {
        CodeAnnotationUsage usage = new CodeAnnotationUsage();
        usage.setId(UUID.randomUUID().toString());
        usage.setAnnotationTypeQualifiedName(extractDecoratorName(decoratorNode, sourceBytes));
        usage.setAnnotatedSymbolId(ownerSymbol.getId());
        usage.setProvenance(EdgeProvenance.AST_EXTRACTION);
        usage.setLine(decoratorNode.getStartPoint().getRow() + 1);
        usage.setColumn(decoratorNode.getStartPoint().getColumn());
        result.getAnnotationUsages().add(usage);
    }

    /**
     * getChildByFieldName 对语言中不存在的字段名会抛 TreeSitterException；
     * 泛走代码对任意节点类型查字段时必须经此兜底。
     */
    private TSNode safeChild(TSNode node, String field) {
        try {
            TSNode c = node.getChildByFieldName(field);
            return (c == null || c.isNull()) ? null : c;
        } catch (Exception e) {
            return null;
        }
    }

    private String nodeText(TSNode node, byte[] sourceBytes) {
        if (node == null || node.isNull()) return "";
        int start = node.getStartByte();
        int end = node.getEndByte();
        if (start < 0 || end > sourceBytes.length || start > end) return "";
        return new String(sourceBytes, start, end - start, StandardCharsets.UTF_8);
    }

    // ===== 过程内数据流（Phase 4，model-extensions §3.4）：单函数 def-use 配对 =====
    private static final int MAX_FLOWS_PER_FUNCTION = 1000;

    private void collectDataFlows(TSNode functionNode, byte[] sourceBytes, CodeSymbol functionSymbol,
                                  CodeFileAnalysisResult result) {
        if (functionNode == null || functionNode.isNull() || functionSymbol == null)
            return;
        List<String[]> defs = new ArrayList<>();  // [varName, defSiteKind, line, column]
        List<String[]> uses = new ArrayList<>();  // [varName, line, column]
        // 参数在 body 之外：先收集参数定义点
        TSNode paramsNode = safeChild(functionNode, "parameters");
        if (paramsNode != null) {
            collectParameterDefs(paramsNode, sourceBytes, defs, 0);
        }
        TSNode bodyNode = safeChild(functionNode, "body");
        if (bodyNode != null) {
            collectDefsUses(bodyNode, sourceBytes, defs, uses, 0);
        }
        int emitted = 0;
        for (String[] use : uses) {
            if (emitted >= MAX_FLOWS_PER_FUNCTION)
                break;
            // F-nop-code-dao-api-core-05：只配位于使用点之前的最近定义，按位置线性扫描
            // （defs/uses 均按遍历序追加，位置有序）。
            long usePos = Long.parseLong(use[1]) * 10000L + Long.parseLong(use[2]);
            int defIdx = -1;
            long defPos = -1;
            for (int i = 0; i < defs.size(); i++) {
                String[] d = defs.get(i);
                if (!d[0].equals(use[0]))
                    continue;
                long pos = Long.parseLong(d[2]) * 10000L + Long.parseLong(d[3]);
                if (pos <= usePos && pos > defPos) {
                    defIdx = i;
                    defPos = pos;
                }
            }
            if (defIdx < 0)
                continue;
            String[] def = defs.get(defIdx);
            CodeDataFlow flow = new CodeDataFlow();
            flow.setId(UUID.randomUUID().toString());
            flow.setEnclosingSymbolId(functionSymbol.getId());
            flow.setVarName(use[0]);
            try {
                flow.setDefSiteKind(CodeDataFlow.DefSiteKind.valueOf(def[1]));
            } catch (IllegalArgumentException e) {
                flow.setDefSiteKind(CodeDataFlow.DefSiteKind.LOCAL);
            }
            flow.setDefLine(Integer.parseInt(def[2]));
            flow.setDefColumn(Integer.parseInt(def[3]));
            flow.setUseLine(Integer.parseInt(use[1]));
            flow.setUseColumn(Integer.parseInt(use[2]));
            flow.setFlowKind("PARAMETER".equals(def[1])
                    ? CodeDataFlow.FlowKind.PARAMETER
                    : CodeDataFlow.FlowKind.ASSIGN);
            flow.setProvenance(EdgeProvenance.AST_EXTRACTION);
            result.getDataFlows().add(flow);
            emitted++;
        }
    }

    private void collectDefsUses(TSNode node, byte[] sourceBytes, List<String[]> defs, List<String[]> uses,
                                 int depth) {
        if (depth > 400 || defs.size() + uses.size() >= MAX_FLOWS_PER_FUNCTION)
            return;
        String type = node.getType();

        // F-nop-code-dao-api-core-05：嵌套函数是独立的 collectDataFlows 单元（根调用传入的是
        // statement_block，此处命中的必然是内层函数），停止下钻避免其局部变量/形参并入外层流。
        if ("function_declaration".equals(type) || "function_expression".equals(type)
                || "arrow_function".equals(type) || "method_definition".equals(type)) {
            return;
        }

        if ("variable_declarator".equals(type)) {
            TSNode nameNode = safeChild(node, "name");
            TSNode valueNode = safeChild(node, "value");
            if (nameNode != null && "identifier".equals(nameNode.getType())) {
                String name = new String(sourceBytes, nameNode.getStartByte(),
                        nameNode.getEndByte() - nameNode.getStartByte(), StandardCharsets.UTF_8);
                defs.add(new String[]{name, "LOCAL",
                        String.valueOf(node.getStartPoint().getRow() + 1),
                        String.valueOf(node.getStartPoint().getColumn())});
            }
            if (valueNode != null) {
                collectUsesOnly(valueNode, sourceBytes, uses, depth + 1);
            }
            return;
        }

        if ("assignment_expression".equals(type)) {
            TSNode leftNode = safeChild(node, "left");
            TSNode rightNode = safeChild(node, "right");
            if (leftNode != null && "identifier".equals(leftNode.getType())) {
                String name = new String(sourceBytes, leftNode.getStartByte(),
                        leftNode.getEndByte() - leftNode.getStartByte(), StandardCharsets.UTF_8);
                defs.add(new String[]{name, "LOCAL",
                        String.valueOf(node.getStartPoint().getRow() + 1),
                        String.valueOf(node.getStartPoint().getColumn())});
            }
            if (rightNode != null) {
                collectUsesOnly(rightNode, sourceBytes, uses, depth + 1);
            }
            return;
        }

        // 常规标识符使用（跳过属性访问的名字、方法名、属性键）
        if ("identifier".equals(type)) {
            TSNode parent = node.getParent();
            boolean isUse = parent.isNull()
                    || !("member_expression".equals(parent.getType())
                            && parent.getChildByFieldName("property") == node)
                    && !("property_identifier".equals(type));
            if (isUse) {
                uses.add(new String[]{new String(sourceBytes, node.getStartByte(),
                        node.getEndByte() - node.getStartByte(), StandardCharsets.UTF_8),
                        String.valueOf(node.getStartPoint().getRow() + 1),
                        String.valueOf(node.getStartPoint().getColumn())});
            }
            return;
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            collectDefsUses(node.getChild(i), sourceBytes, defs, uses, depth + 1);
        }
    }

    /**
     * 从 formal_parameters / required_parameter / optional_parameter 子树收集参数定义点。
     */
    private void collectParameterDefs(TSNode node, byte[] sourceBytes, List<String[]> defs, int depth) {
        if (depth > 100 || defs.size() >= MAX_FLOWS_PER_FUNCTION)
            return;
        String type = node.getType();
        if ("formal_parameters".equals(type)) {
            for (int i = 0; i < node.getChildCount(); i++) {
                collectParameterDefs(node.getChild(i), sourceBytes, defs, depth + 1);
            }
            return;
        }
        if ("required_parameter".equals(type) || "optional_parameter".equals(type)) {
            TSNode nameNode = safeChild(node, "pattern");
            if (nameNode == null) {
                nameNode = safeChild(node, "name");
            }
            if (nameNode != null && "identifier".equals(nameNode.getType())) {
                defs.add(new String[]{nodeText(nameNode, sourceBytes), "PARAMETER",
                        String.valueOf(node.getStartPoint().getRow() + 1),
                        String.valueOf(node.getStartPoint().getColumn())});
            }
            return;
        }
        // 装饰器等子树不再深入
    }

    // F-nop-code-dao-api-core-11：去掉误用的 width（实为子节点下标）阈值，
    // 深度上限 + MAX_FLOWS_PER_FUNCTION 已兜底，宽字面量的第 201 个子树不再被静默丢弃。
    private void collectUsesOnly(TSNode node, byte[] sourceBytes, List<String[]> uses, int depth) {
        if (depth > 400 || uses.size() >= MAX_FLOWS_PER_FUNCTION)
            return;
        String type = node.getType();
        if ("identifier".equals(type)) {
            TSNode parent = node.getParent();
            boolean isProp = !parent.isNull() && "member_expression".equals(parent.getType())
                    && parent.getChildByFieldName("property") == node;
            if (!isProp) {
                uses.add(new String[]{new String(sourceBytes, node.getStartByte(),
                        node.getEndByte() - node.getStartByte(), StandardCharsets.UTF_8),
                        String.valueOf(node.getStartPoint().getRow() + 1),
                        String.valueOf(node.getStartPoint().getColumn())});
            }
            return;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectUsesOnly(node.getChild(i), sourceBytes, uses, depth + 1);
        }
    }

    private void walkNodeForCalls(TSNode node, String source, byte[] sourceBytes,
                                  CodeSymbol callerSymbol, CodeFileAnalysisResult result) {
        String type = node.getType();

        if ("call_expression".equals(type)) {
            CodeMethodCall call = new CodeMethodCall();
            call.setId(UUID.randomUUID().toString());
            call.setCallerId(callerSymbol.getId());
            call.setProvenance(EdgeProvenance.AST_EXTRACTION);
            call.setLine(node.getStartPoint().getRow() + 1);
            call.setColumn(node.getStartPoint().getColumn());

            TSNode funcNode = node.getChildByFieldName("function");
            if (!funcNode.isNull()) {
                String funcType = funcNode.getType();
                if ("member_expression".equals(funcType)) {
                    TSNode propNode = funcNode.getChildByFieldName("property");
                    if (!propNode.isNull()) {
                        call.setMethodName(getNodeText(propNode, sourceBytes));
                    }
                    TSNode objNode = funcNode.getChildByFieldName("object");
                    if (!objNode.isNull()) {
                        call.setContext(getNodeText(objNode, sourceBytes));
                    }
                } else {
                    call.setMethodName(getNodeText(funcNode, sourceBytes));
                }
            }

            if (call.getMethodName() != null) {
                result.getCalls().add(call);
            }
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            TSNode child = node.getChild(i);
            if (child != null && child.isNamed()) {
                walkNodeForCalls(child, source, sourceBytes, callerSymbol, result);
            }
        }
    }

    private String extractDecoratorName(TSNode decoratorNode, byte[] sourceBytes) {
        int count = decoratorNode.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = decoratorNode.getChild(i);
            if (child.isNamed()) {
                if ("identifier".equals(child.getType())) {
                    return getNodeText(child, sourceBytes);
                } else if ("call_expression".equals(child.getType())) {
                    TSNode funcNode = child.getChildByFieldName("function");
                    if (!funcNode.isNull()) {
                        return getNodeText(funcNode, sourceBytes);
                    }
                    int callCount = child.getChildCount();
                    for (int j = 0; j < callCount; j++) {
                        TSNode callChild = child.getChild(j);
                        if (callChild.isNamed()) {
                            return getNodeText(callChild, sourceBytes);
                        }
                    }
                }
                return getNodeText(child, sourceBytes);
            }
        }
        return getNodeText(decoratorNode, sourceBytes);
    }

    /**
     * Tree-sitter does NOT provide node.getText(). Use byte offsets instead.
     */
    private String getNodeText(TSNode node, byte[] sourceBytes) {
        int startByte = node.getStartByte();
        int endByte = node.getEndByte();
        if (startByte >= endByte) {
            return "";
        }
        if (endByte > sourceBytes.length) {
            endByte = sourceBytes.length;
        }
        return new String(sourceBytes, startByte, endByte - startByte, StandardCharsets.UTF_8);
    }


    /**
     * 函数/方法符号的补充提取：export 可见性、返回类型 usage、泛型参数。
     * export 判定：tree-sitter 中 export 声明将声明包在 export_statement 内。
     */
    private void enrichCallableSymbol(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                                      CodeSymbol symbol) {
        TSNode parent = node.getParent();
        if (!parent.isNull() && "export_statement".equals(parent.getType())) {
            symbol.setExportedFlag(true);
        }

        TSNode returnTypeNode = safeChild(node, "return_type");
        if (returnTypeNode != null) {
            String returnType = getNodeText(returnTypeNode, sourceBytes);
            if (returnType != null && !returnType.isEmpty()) {
                // return_type 字段文本形如 ": Bar"——去掉前导冒号与空白
                returnType = returnType.trim();
                if (returnType.startsWith(":")) {
                    returnType = returnType.substring(1).trim();
                }
                String shortName = returnType;
                int lt = shortName.indexOf('<');
                if (lt >= 0) shortName = shortName.substring(0, lt);
                int dot = shortName.lastIndexOf('.');
                if (dot >= 0) shortName = shortName.substring(dot + 1);
                CodeSymbol target = findSymbolByShortNameInResult(result, shortName);
                if (target != null) {
                    CodeUsage usage = new CodeUsage();
                    usage.setId(UUID.randomUUID().toString());
                    usage.setSourceSymbolId(symbol.getId());
                    usage.setKind(CodeUsageKind.RETURNS);
                    usage.setTargetQualifiedName(returnType);
                    usage.setResolvedTargetId(target.getId());
                    usage.setProvenance(EdgeProvenance.AST_EXTRACTION);
                    usage.setLine(returnTypeNode.getStartPoint().getRow() + 1);
                    usage.setColumn(returnTypeNode.getStartPoint().getColumn());
                    result.getUsages().add(usage);
                } else if (!io.nop.code.core.analyzer.KnownTypeFilter
                        .isKnownTypeScriptType(shortName)) {
                    // plan 2649 F-03 白名单裁定：TS 内建返回类型不登记 PENDING（永不可回填）
                    CodeUnresolvedRef ref = new CodeUnresolvedRef();
                    ref.setId(UUID.randomUUID().toString());
                    ref.setFromSymbolId(symbol.getId());
                    ref.setReferenceName(returnType);
                    ref.setReferenceKind(CodeUsageKind.RETURNS);
                    ref.setLine(returnTypeNode.getStartPoint().getRow() + 1);
                    ref.setColumn(returnTypeNode.getStartPoint().getColumn());
                    ref.setCandidates(java.util.Collections.singletonList(shortName));
                    ref.setStatus(CodeUnresolvedRef.UnresolvedRefStatus.PENDING);
                    result.getUnresolvedRefs().add(ref);
                }
            }
        }

        TSNode typeParamsNode = safeChild(node, "type_parameters");
        if (typeParamsNode != null) {
            String tp = getNodeText(typeParamsNode, sourceBytes);
            if (tp != null && !tp.isEmpty()) {
                symbol.setTypeParameters(tp);
            }
        }
    }

    /**
     * F-nop-code-dao-api-core-10：与 Java 版对齐——仅类型符号可作为返回类型目标，
     * 同名方法/变量不再产生错误的 RETURNS usage 边。
     */
    private CodeSymbol findSymbolByShortNameInResult(CodeFileAnalysisResult result, String shortName) {
        for (CodeSymbol s : result.getSymbols()) {
            if (CodeSymbolKind.isTypeKind(s.getKind()) && s.getName() != null
                    && s.getName().equals(shortName)) {
                return s;
            }
        }
        return null;
    }

    private String getName(TSNode node, String source, byte[] sourceBytes) {
        TSNode nameNode = node.getChildByFieldName("name");
        if (!nameNode.isNull()) {
            String text = getNodeText(nameNode, sourceBytes);
            if (text != null && !text.isEmpty()) {
                return text;
            }
        }
        return "<anonymous>";
    }

    /**
     * Set line info converting from tree-sitter 0-based to CodeSymbol 1-based rows.
     */
    private void setLineInfo(CodeSymbol symbol, TSNode node) {
        symbol.setLine(node.getStartPoint().getRow() + 1);
        symbol.setColumn(node.getStartPoint().getColumn());
        symbol.setEndLine(node.getEndPoint().getRow() + 1);
        symbol.setEndColumn(node.getEndPoint().getColumn());
    }

    private CodeAccessModifier getAccessModifier(TSNode node, String source, byte[] sourceBytes) {
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getChild(i);
            if ("accessibility_modifier".equals(child.getType())) {
                String text = getNodeText(child, sourceBytes);
                if ("public".equals(text)) {
                    return CodeAccessModifier.PUBLIC;
                } else if ("private".equals(text)) {
                    return CodeAccessModifier.PRIVATE;
                } else if ("protected".equals(text)) {
                    return CodeAccessModifier.PROTECTED;
                }
            }
        }
        return CodeAccessModifier.NO_MODIFIER;
    }

    private boolean hasModifier(TSNode node, String modifier) {
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getChild(i);
            if (modifier.equals(child.getType())) {
                return true;
            }
        }
        return false;
    }

    private boolean isMethodLike(CodeSymbol symbol) {
        return symbol.getKind() == CodeSymbolKind.METHOD
                || symbol.getKind() == CodeSymbolKind.CONSTRUCTOR
                || symbol.getKind() == CodeSymbolKind.FUNCTION;
    }

    private boolean isTypeSymbol(CodeSymbol symbol) {
        return symbol.getKind() == CodeSymbolKind.CLASS
                || symbol.getKind() == CodeSymbolKind.INTERFACE
                || symbol.getKind() == CodeSymbolKind.ENUM;
    }

    /**
     * Deterministic identity of one symbol: id and symbolKey come from the same final key,
     * so they can never disagree. The occurrence ordinal is non-zero only when this file
     * emits the same natural key more than once (deterministic source order).
     */
    private void assignSymbolId(CodeSymbol symbol, String indexId, Map<String, Integer> keyOccurrences,
                                CodeSymbolKind kind, String declaringTypeFqn, String memberName,
                                List<String> params) {
        String typeFqn = declaringTypeFqn == null ? "" : declaringTypeFqn;
        String member = memberName == null ? "" : memberName;
        int ordinal = nextOrdinal(keyOccurrences, occurrenceKey(kind, typeFqn, member, params));
        SymbolKey key = SymbolKeyBuilder.create().language(CodeLanguage.TYPESCRIPT)
                .kind(kind)
                .declaringTypeFqn(typeFqn)
                .memberName(member)
                .params(params)
                .occurrenceOrdinal(ordinal)
                .build();
        symbol.setId(SymbolIds.symbolId(indexId, key));
        symbol.setSymbolKey(key.encode());
        symbol.setSymbolKeyVersion(1);
    }

    private int nextOrdinal(Map<String, Integer> keyOccurrences, String naturalKey) {
        return keyOccurrences.merge(naturalKey, 1, Integer::sum) - 1;
    }

    /**
     * Pre-ordinal occurrence key: the SymbolKey fields joined with NUL. Counting on it lets
     * the final SymbolKey be built exactly once, with its ordinal already applied.
     */
    private String occurrenceKey(CodeSymbolKind kind, String declaringTypeFqn, String memberName,
                                 List<String> params) {
        StringBuilder sb = new StringBuilder();
        sb.append(kind.name()).append('\u0000').append(declaringTypeFqn).append('\u0000').append(memberName);
        if (params != null) {
            for (String param : params) {
                sb.append('\u0000').append(param == null ? "" : param);
            }
        }
        return sb.toString();
    }

    /** Enclosing symbol's qualified name, or the file/module prefix for a top-level symbol. */
    private String declaringTypeFqn(CodeSymbol parentSymbol, String qualifiedPrefix) {
        if (parentSymbol != null && parentSymbol.getQualifiedName() != null) {
            return parentSymbol.getQualifiedName();
        }
        return qualifiedPrefix == null ? "" : qualifiedPrefix;
    }

    /**
     * Parameter type texts of a callable, generics stripped, in declaration order.
     * A parameter without an explicit type annotation contributes its parameter name:
     * untyped parameters are common in TypeScript, and the name keeps same-arity
     * signatures distinguishable instead of collapsing them onto one empty type.
     */
    private List<String> getParameterTypes(TSNode node, byte[] sourceBytes) {
        List<String> params = new ArrayList<>();
        TSNode parameters = safeChild(node, "parameters");
        if (parameters == null) {
            return params;
        }
        int count = parameters.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode parameter = parameters.getChild(i);
            if (parameter == null || !parameter.isNamed()) {
                continue;
            }
            String typeText = findTypeAnnotationText(parameter, sourceBytes, 0);
            if (typeText == null || typeText.isEmpty()) {
                typeText = parameterName(parameter, sourceBytes);
            }
            params.add(JvmNames.stripGenerics(typeText));
        }
        return params;
    }

    private String findTypeAnnotationText(TSNode node, byte[] sourceBytes, int depth) {
        if (depth > 3) {
            return null;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = node.getChild(i);
            if (child == null) {
                continue;
            }
            if ("initializer".equals(child.getType())) {
                continue;
            }
            if ("type_annotation".equals(child.getType())) {
                String text = getNodeText(child, sourceBytes).trim();
                if (text.startsWith(":")) {
                    text = text.substring(1).trim();
                }
                return text;
            }
            String nested = findTypeAnnotationText(child, sourceBytes, depth + 1);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private String parameterName(TSNode parameter, byte[] sourceBytes) {
        TSNode pattern = safeChild(parameter, "pattern");
        if (pattern != null) {
            return getNodeText(pattern, sourceBytes).replace("...", "").trim();
        }
        int count = parameter.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = parameter.getChild(i);
            if (child == null || !child.isNamed() || "type_annotation".equals(child.getType())
                    || "initializer".equals(child.getType())) {
                continue;
            }
            return getNodeText(child, sourceBytes).replace("...", "").trim();
        }
        return "";
    }

    private void walkChildren(TSNode node, String source, byte[] sourceBytes, CodeFileAnalysisResult result,
                              String qualifiedPrefix, CodeSymbol parentSymbol, String indexId,
                              Map<String, Integer> keyOccurrences) {
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = node.getChild(i);
            walkNode(child, source, sourceBytes, result, qualifiedPrefix, parentSymbol, indexId, keyOccurrences);
        }
    }

    /**
     * Build a qualified-name prefix from the file path: strips the {@code src/} prefix and the
     * file extension, then joins path segments with dots (e.g. {@code src/app/util.ts} →
     * {@code app.util}).
     */
    private String buildQualifiedPrefix(String filePath) {
        if (filePath == null || filePath.isEmpty()) {
            return "";
        }
        String normalized = filePath.replace('\\', '/');
        int srcIdx = normalized.indexOf("src/");
        if (srcIdx >= 0) {
            normalized = normalized.substring(srcIdx + 4);
        }
        int dotIdx = normalized.lastIndexOf('.');
        if (dotIdx > 0) {
            normalized = normalized.substring(0, dotIdx);
        }
        return normalized.replace('/', '.');
    }

    private static String extractRawType(String typeText) {
        if (typeText == null) return null;
        int idx = typeText.indexOf('<');
        return idx >= 0 ? typeText.substring(0, idx) : typeText;
    }

    // ====== N5.1: import collection + callee qualified-name candidates ======

    /**
     * Collects import statements: whole-statement text goes into {@code result.getImports()}
     * (TypeScriptImportResolver parses the specifier out of the quotes), and named imports
     * build a local-binding-name → module qualified-name prefix map for call resolution.
     * Alias imports ({@code import { a as c }}) are keyed by the local binding name {@code c}.
     */
    private Map<String, String[]> collectImports(TSNode root, byte[] sourceBytes, String filePath,
                                                 CodeFileAnalysisResult result) {
        Map<String, String[]> prefixAndNameByLocalName = new LinkedHashMap<>();
        collectImportStatements(root, sourceBytes, filePath, result, prefixAndNameByLocalName);
        return prefixAndNameByLocalName;
    }

    private void collectImportStatements(TSNode node, byte[] sourceBytes, String filePath,
                                         CodeFileAnalysisResult result,
                                         Map<String, String[]> prefixAndNameByLocalName) {
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = node.getChild(i);
            if (child == null || !child.isNamed()) continue;
            if ("import_statement".equals(child.getType())) {
                String statement = getNodeText(child, sourceBytes);
                result.getImports().add(statement);
                collectNamedImports(child, sourceBytes, filePath, statement, prefixAndNameByLocalName);
                continue;
            }
            collectImportStatements(child, sourceBytes, filePath, result, prefixAndNameByLocalName);
        }
    }

    private void collectNamedImports(TSNode importStatement, byte[] sourceBytes, String filePath,
                                     String statement, Map<String, String[]> prefixAndNameByLocalName) {
        String modulePrefix = buildModulePrefix(filePath, statement);
        if (modulePrefix == null) return;

        TSNode importClause = findChildByType(importStatement, "import_clause");
        if (importClause == null) return;
        TSNode namedImports = findChildByType(importClause, "named_imports");
        if (namedImports == null) return;

        int count = namedImports.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode specifier = namedImports.getChild(i);
            if (specifier == null || !specifier.isNamed()
                    || !"import_specifier".equals(specifier.getType())) {
                continue;
            }
            TSNode aliasNode = specifier.getChildByFieldName("alias");
            TSNode nameNode = specifier.getChildByFieldName("name");
            if (nameNode == null || nameNode.isNull()) continue;
            String originalName = getNodeText(nameNode, sourceBytes);
            String localName = !aliasNode.isNull() ? getNodeText(aliasNode, sourceBytes) : originalName;
            // local binding name is only the key; the qualified name must use the ORIGINAL
            // exported name (the target symbol is declared under it)
            prefixAndNameByLocalName.putIfAbsent(localName, new String[]{modulePrefix, originalName});
        }
    }

    private TSNode findChildByType(TSNode node, String type) {
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = node.getChild(i);
            if (child != null && child.isNamed() && type.equals(child.getType())) {
                return child;
            }
        }
        return null;
    }

    /**
     * Module qualified-name prefix for an import statement: relative specifiers resolve
     * against the importing file's directory; the candidate path (extension stripped) goes
     * through the same {@link #buildQualifiedPrefix} rule as symbol qualified names. If the
     * target file does not exist the constructed qn simply matches no symbol and the call
     * stays INFERRED (never a false edge).
     */
    private String buildModulePrefix(String filePath, String importStatement) {
        String specifier = extractModuleSpecifier(importStatement);
        if (specifier == null || !(specifier.startsWith("./") || specifier.startsWith("../"))) {
            return null;
        }
        String normalizedPath = filePath.replace('\\', '/');
        int lastSlash = normalizedPath.lastIndexOf('/');
        String dir = lastSlash >= 0 ? normalizedPath.substring(0, lastSlash) : "";
        String combined = dir.isEmpty() ? specifier : dir + "/" + specifier;
        String[] parts = combined.split("/");
        List<String> stack = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
                continue;
            }
            stack.add(part);
        }
        if (stack.isEmpty()) return null;
        String last = stack.get(stack.size() - 1);
        int dotIdx = last.lastIndexOf('.');
        if (dotIdx > 0 && ("ts".equals(last.substring(dotIdx + 1)) || "tsx".equals(last.substring(dotIdx + 1)))) {
            stack.set(stack.size() - 1, last.substring(0, dotIdx));
        }
        return buildQualifiedPrefix(String.join("/", stack));
    }

    private String extractModuleSpecifier(String importStatement) {
        int singleQuote = importStatement.indexOf('\'');
        int doubleQuote = importStatement.indexOf('"');
        int firstQuote = singleQuote >= 0 && doubleQuote >= 0
                ? Math.min(singleQuote, doubleQuote)
                : Math.max(singleQuote, doubleQuote);
        if (firstQuote < 0) return null;
        char quoteChar = importStatement.charAt(firstQuote);
        int endQuote = importStatement.indexOf(quoteChar, firstQuote + 1);
        if (endQuote < 0) return null;
        return importStatement.substring(firstQuote + 1, endQuote);
    }

    /**
     * Post-walk resolution of callee qualified-name candidates. Local symbols win over
     * imports; only FUNCTION and METHOD kinds enter the local map so a same-named field or
     * interface method signature cannot produce a false edge.
     */
    private void resolveCallCandidates(CodeFileAnalysisResult result, Map<String, String[]> importBindingByLocalName) {
        Map<String, String> localQnByName = new LinkedHashMap<>();
        for (CodeSymbol symbol : result.getSymbols()) {
            if (symbol.getKind() != CodeSymbolKind.FUNCTION && symbol.getKind() != CodeSymbolKind.METHOD) {
                continue;
            }
            String name = symbol.getName();
            if (name == null || name.isEmpty() || symbol.getQualifiedName() == null) continue;
            localQnByName.putIfAbsent(name, symbol.getQualifiedName());
        }
        if (localQnByName.isEmpty() && importBindingByLocalName.isEmpty()) return;

        for (CodeMethodCall call : result.getCalls()) {
            if (call.getCalleeQualifiedName() != null || call.getMethodName() == null) continue;

            String context = call.getContext();
            if (context == null || context.isEmpty()) {
                String qn = localQnByName.get(call.getMethodName());
                if (qn == null) {
                    String[] binding = importBindingByLocalName.get(call.getMethodName());
                    if (binding != null) qn = binding[0] + "." + binding[1];
                }
                call.setCalleeQualifiedName(qn);
                continue;
            }

            String root = context;
            int dotIdx = root.indexOf('.');
            if (dotIdx > 0) root = root.substring(0, dotIdx);

            if ("this".equals(context) || "this".equals(root)) {
                call.setCalleeQualifiedName(localQnByName.get(call.getMethodName()));
                continue;
            }

            String[] binding = importBindingByLocalName.get(root);
            if (binding != null) {
                call.setCalleeQualifiedName(binding[0] + "." + binding[1] + "." + call.getMethodName());
            }
        }
    }

}
