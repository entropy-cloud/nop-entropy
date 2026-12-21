package io.nop.code.lang.python;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.nop.treesitter.compat.TSNode;
import io.nop.treesitter.compat.TSParser;
import io.nop.treesitter.compat.TSTree;
import io.nop.treesitter.compat.TreeSitterPython;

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
import io.nop.code.core.model.EdgeProvenance;
/**
 * Python文件分析器
 * 使用 nop-treesitter 纯 Java 运行时解析 Python 源代码，提取符号信息、继承关系等
 */
public class PythonCodeFileAnalyzer implements ICodeFileAnalyzer {

    private static final TreeSitterPython TS_LANGUAGE = new TreeSitterPython();

    @Override
    public CodeLanguage getLanguage() {
        return CodeLanguage.PYTHON;
    }

    @Override
    public CodeFileAnalysisResult analyze(String filePath, String sourceCode) {
        return analyze(CodeAnalysisContext.of(filePath, sourceCode));
    }

    @Override
    public CodeFileAnalysisResult analyze(CodeAnalysisContext context) {
        String filePath = context.getFilePath();
        String sourceCode = context.getSourceCode();
        if (sourceCode == null || sourceCode.isBlank()) {
            return null;
        }

        String moduleName = pathToModuleName(filePath);
        AnalysisScope scope = new AnalysisScope(context.getIndexId());

        TSParser parser = new TSParser();
        parser.setLanguage(TS_LANGUAGE);

        TSTree tree = parser.parseString(null, sourceCode);
        if (tree == null) {
            return null;
        }

        TSNode root = tree.getRootNode();
        CodeFileAnalysisResult result = new CodeFileAnalysisResult();
        result.setFilePath(filePath);
        result.setSourceCode(sourceCode);
        result.setLineCount(countLines(sourceCode));
        result.setLanguage(CodeLanguage.PYTHON);

        walkNode(root, sourceCode, moduleName, null, result, scope);

        tree = null;
        return result;
    }

    @Override
    public List<String> getFileExtensions() {
        return Collections.singletonList(".py");
    }

    // ---- node text helper ----

    private static String nodeText(TSNode node, String source) {
        int startByte = node.getStartByte();
        int endByte = node.getEndByte();
        if (startByte >= endByte) {
            return "";
        }
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        if (endByte > bytes.length) {
            endByte = bytes.length;
        }
        return new String(bytes, startByte, endByte - startByte, StandardCharsets.UTF_8);
    }

    // ---- tree walking ----

    private void walkNode(TSNode node, String source, String modulePrefix,
                          CodeSymbol parentSymbol, CodeFileAnalysisResult result, AnalysisScope scope) {
        String type = node.getType();
        int childCount = node.getChildCount();

        if ("class_definition".equals(type)) {
            visitClassDefinition(node, source, modulePrefix, parentSymbol, result, scope);
            return;
        }

        if ("function_definition".equals(type)) {
            visitFunctionDefinition(node, source, modulePrefix, parentSymbol, result, scope);
            return;
        }

        if ("decorator".equals(type)) {
            visitDecorator(node, source, parentSymbol, result);
        }

        if ("import_statement".equals(type) || "import_from_statement".equals(type)) {
            visitImport(node, source, result);
        }

        for (int i = 0; i < childCount; i++) {
            TSNode child = node.getChild(i);
            if (child != null) {
                walkNode(child, source, modulePrefix, parentSymbol, result, scope);
            }
        }
    }

    private void visitClassDefinition(TSNode node, String source, String modulePrefix,
                                      CodeSymbol parentSymbol, CodeFileAnalysisResult result,
                                      AnalysisScope scope) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setKind(CodeSymbolKind.CLASS);

        String className = getFirstChildByType(node, "identifier")
                .map(id -> nodeText(id, source)).orElse("Unknown");
        symbol.setName(className);

        String qualifiedName = buildQualifiedName(modulePrefix, parentSymbol, className);
        symbol.setQualifiedName(qualifiedName);
        applySymbolIdentity(symbol, scope, CodeSymbolKind.CLASS,
                declaringScope(modulePrefix, parentSymbol), className, Collections.emptyList());

        symbol.setAccessModifier(inferAccessModifier(className));

        // tree-sitter rows are 0-based, convert to 1-based
        symbol.setLine(node.getStartPoint().getRow() + 1);
        symbol.setEndLine(node.getEndPoint().getRow() + 1);
        symbol.setColumn(node.getStartPoint().getColumn());
        symbol.setEndColumn(node.getEndPoint().getColumn());

        if (parentSymbol != null) {
            symbol.setParentId(parentSymbol.getId());
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        }

        // Handle argument_list for base classes: class Foo(Base1, Base2)
        TSNode argList = getFirstChildByType(node, "argument_list").orElse(null);
        if (argList != null) {
            extractInheritances(argList, source, symbol, result);
        }

        processDecoratorsOnDefinition(node, source, symbol, result);

        TSNode classBlock = getFirstChildByType(node, "block").orElse(null);
        if (classBlock != null) {
            String doc = extractDocstring(classBlock, source);
            if (doc != null) {
                symbol.setDocumentation(doc);
            }
        }

        result.getSymbols().add(symbol);

        TSNode block = getFirstChildByType(node, "block").orElse(null);
        if (block != null) {
            walkBlockChildren(block, source, modulePrefix, symbol, result, scope);
        }
    }

    private void visitFunctionDefinition(TSNode node, String source, String modulePrefix,
                                         CodeSymbol parentSymbol, CodeFileAnalysisResult result,
                                         AnalysisScope scope) {
        CodeSymbol symbol = new CodeSymbol();

        boolean isMethod = parentSymbol != null && parentSymbol.getKind() == CodeSymbolKind.CLASS;
        symbol.setKind(isMethod ? CodeSymbolKind.METHOD : CodeSymbolKind.FUNCTION);

        String funcName = getFirstChildByType(node, "identifier")
                .map(id -> nodeText(id, source)).orElse("Unknown");
        symbol.setName(funcName);

        String qualifiedName = buildQualifiedName(modulePrefix, parentSymbol, funcName);
        symbol.setQualifiedName(qualifiedName);

        symbol.setAccessModifier(inferAccessModifier(funcName));

        symbol.setLine(node.getStartPoint().getRow() + 1);
        symbol.setEndLine(node.getEndPoint().getRow() + 1);
        symbol.setColumn(node.getStartPoint().getColumn());
        symbol.setEndColumn(node.getEndPoint().getColumn());

        if (parentSymbol != null) {
            symbol.setParentId(parentSymbol.getId());
            symbol.setDeclaringSymbolId(parentSymbol.getId());
        }

        TSNode params = getFirstChildByType(node, "parameters").orElse(null);
        applySymbolIdentity(symbol, scope, symbol.getKind(),
                declaringScope(modulePrefix, parentSymbol), funcName, parameterTypeTexts(params, source));
        if (params != null) {
            symbol.setSignature(funcName + nodeText(params, source));
        } else {
            symbol.setSignature(funcName + "()");
        }

        // Check for async
        for (int i = 0; i < node.getChildCount(); i++) {
            TSNode child = node.getChild(i);
            if (child != null && "async".equals(child.getType())) {
                symbol.setAsyncFlag(true);
                break;
            }
        }

        processDecoratorsOnDefinition(node, source, symbol, result);

        TSNode funcBlock = getFirstChildByType(node, "block").orElse(null);
        if (funcBlock != null) {
            String doc = extractDocstring(funcBlock, source);
            if (doc != null) {
                symbol.setDocumentation(doc);
            }
        }

        result.getSymbols().add(symbol);

        TSNode block = getFirstChildByType(node, "block").orElse(null);
        if (block != null) {
            walkBlockChildren(block, source, modulePrefix, symbol, result, scope);
            walkBlockForCalls(block, source, symbol, result);
        }
    }

    private void visitDecorator(TSNode node, String source, CodeSymbol parentSymbol,
                                CodeFileAnalysisResult result) {
        // Decorators are processed in processDecoratorsOnDefinition instead
    }

    private void visitImport(TSNode node, String source, CodeFileAnalysisResult result) {
        String importText = nodeText(node, source);
        result.getImports().add(importText);
    }

    private void processDecoratorsOnDefinition(TSNode defNode, String source,
                                               CodeSymbol symbol, CodeFileAnalysisResult result) {
        TSNode parent = defNode.getParent();
        if (parent == null) return;

        // Find this node's index in parent
        int defIndex = -1;
        for (int i = 0; i < parent.getChildCount(); i++) {
            TSNode child = parent.getChild(i);
            if (child != null && TSNode.eq(child, defNode)) {
                defIndex = i;
                break;
            }
        }

        // Walk backwards to find decorators
        for (int i = defIndex - 1; i >= 0; i--) {
            TSNode sibling = parent.getChild(i);
            if (sibling == null) break;
            if ("decorator".equals(sibling.getType())) {
                CodeAnnotationUsage usage = new CodeAnnotationUsage();
                usage.setId(UUID.randomUUID().toString());
                usage.setAnnotatedSymbolId(symbol.getId());
                usage.setProvenance(EdgeProvenance.AST_EXTRACTION);
                usage.setLine(sibling.getStartPoint().getRow() + 1);
                usage.setColumn(sibling.getStartPoint().getColumn());

                String decoratorText = nodeText(sibling, source);
                if (decoratorText.startsWith("@")) {
                    decoratorText = decoratorText.substring(1);
                }
                int parenIdx = decoratorText.indexOf('(');
                if (parenIdx > 0) {
                    String args = decoratorText.substring(parenIdx);
                    decoratorText = decoratorText.substring(0, parenIdx);
                    usage.setAttributes(args);
                }
                usage.setAnnotationTypeQualifiedName(decoratorText);

                result.getAnnotationUsages().add(usage);
            } else {
                break;
            }
        }
    }

    private void extractInheritances(TSNode argList, String source,
                                     CodeSymbol classSymbol, CodeFileAnalysisResult result) {
        for (int i = 0; i < argList.getChildCount(); i++) {
            TSNode child = argList.getChild(i);
            if (child == null) continue;
            if (child.isNamed()) {
                CodeInheritance inheritance = new CodeInheritance();
                inheritance.setId(UUID.randomUUID().toString());
                inheritance.setSubTypeId(classSymbol.getId());
                inheritance.setSuperTypeQualifiedName(nodeText(child, source));
                inheritance.setRelationType(CodeRelationType.EXTENDS);
                inheritance.setProvenance(EdgeProvenance.AST_EXTRACTION);
                result.getInheritances().add(inheritance);
            }
        }
    }


    private boolean isTripleQuoted(String text) {
        if (text == null || text.length() < 6) return false;
        char c = text.charAt(0);
        if (c != '"' && c != '\'') return false;
        return text.charAt(1) == c && text.charAt(2) == c
                && text.charAt(text.length() - 1) == c && text.charAt(text.length() - 2) == c
                && text.charAt(text.length() - 3) == c;
    }

    private String extractDocstring(TSNode block, String source) {
        if (block == null) return null;
        for (int i = 0; i < block.getChildCount(); i++) {
            TSNode child = block.getChild(i);
            if (!child.isNamed()) continue;
            if ("expression_statement".equals(child.getType())) {
                for (int j = 0; j < child.getChildCount(); j++) {
                    TSNode stmtChild = child.getChild(j);
                    String nodeType = stmtChild.getType();
                    if (stmtChild.isNamed() && ("string".equals(nodeType) || "string_literal".equals(nodeType))) {
                        String text = nodeText(stmtChild, source);
                        if (isTripleQuoted(text)) {
                            return text.substring(3, text.length() - 3).trim();
                        } else if (text.length() >= 2) {
                            return text.substring(1, text.length() - 1).trim();
                        }
                        return text;
                    }
                }
            }
            break;
        }
        return null;
    }

    private void walkBlockChildren(TSNode block, String source, String modulePrefix,
                                   CodeSymbol parentSymbol, CodeFileAnalysisResult result,
                                   AnalysisScope scope) {
        for (int i = 0; i < block.getChildCount(); i++) {
            TSNode child = block.getChild(i);
            if (child == null) continue;
            String type = child.getType();

            if ("class_definition".equals(type)) {
                visitClassDefinition(child, source, modulePrefix, parentSymbol, result, scope);
            } else if ("function_definition".equals(type)) {
                visitFunctionDefinition(child, source, modulePrefix, parentSymbol, result, scope);
            } else if ("decorator".equals(type)) {
                // Skip standalone decorators; they're handled by processDecoratorsOnDefinition
            } else if ("expression_statement".equals(type)) {
                walkExpressionStatement(child, source, modulePrefix, parentSymbol, result, scope);
            } else if ("if_statement".equals(type) || "elif_clause".equals(type) || "else_clause".equals(type)) {
                walkControlFlowBlocks(child, source, modulePrefix, parentSymbol, result, scope);
            } else if ("for_statement".equals(type) || "while_statement".equals(type)) {
                walkControlFlowBlocks(child, source, modulePrefix, parentSymbol, result, scope);
            } else if ("with_statement".equals(type) || "try_statement".equals(type)) {
                walkControlFlowBlocks(child, source, modulePrefix, parentSymbol, result, scope);
            } else if ("except_clause".equals(type) || "finally_clause".equals(type)) {
                walkControlFlowBlocks(child, source, modulePrefix, parentSymbol, result, scope);
            }
        }
    }

    private void walkControlFlowBlocks(TSNode node, String source, String modulePrefix,
                                       CodeSymbol parentSymbol, CodeFileAnalysisResult result,
                                       AnalysisScope scope) {
        for (int i = 0; i < node.getChildCount(); i++) {
            TSNode child = node.getChild(i);
            if (child == null) continue;
            String type = child.getType();
            if ("block".equals(type)) {
                walkBlockChildren(child, source, modulePrefix, parentSymbol, result, scope);
            }
        }
    }

    private void walkExpressionStatement(TSNode exprStmt, String source, String modulePrefix,
                                         CodeSymbol parentSymbol, CodeFileAnalysisResult result,
                                         AnalysisScope scope) {
        for (int i = 0; i < exprStmt.getChildCount(); i++) {
            TSNode child = exprStmt.getChild(i);
            if (child == null) continue;
            if ("assignment".equals(child.getType())) {
                TSNode lhs = child.getChild(0);
                if (lhs != null && lhs.isNamed()) {
                    CodeSymbol fieldSymbol = new CodeSymbol();
                    fieldSymbol.setKind(CodeSymbolKind.FIELD);
                    String fieldName = nodeText(lhs, source);
                    fieldSymbol.setName(fieldName);
                    String qn = buildQualifiedName(modulePrefix, parentSymbol, fieldSymbol.getName());
                    fieldSymbol.setQualifiedName(qn);
                    applySymbolIdentity(fieldSymbol, scope, CodeSymbolKind.FIELD,
                            declaringScope(modulePrefix, parentSymbol), fieldName, Collections.emptyList());
                    fieldSymbol.setAccessModifier(inferAccessModifier(fieldSymbol.getName()));
                    fieldSymbol.setLine(lhs.getStartPoint().getRow() + 1);
                    fieldSymbol.setEndLine(lhs.getEndPoint().getRow() + 1);
                    if (parentSymbol != null) {
                        fieldSymbol.setParentId(parentSymbol.getId());
                        fieldSymbol.setDeclaringSymbolId(parentSymbol.getId());
                    }
                    result.getSymbols().add(fieldSymbol);
                }
            }
        }
    }

    private void walkBlockForCalls(TSNode block, String source,
                                   CodeSymbol callerSymbol, CodeFileAnalysisResult result) {
        walkNodeForCalls(block, source, callerSymbol, result);
    }

    private void walkNodeForCalls(TSNode node, String source,
                                  CodeSymbol callerSymbol, CodeFileAnalysisResult result) {
        String type = node.getType();

        if ("call".equals(type)) {
            CodeMethodCall call = new CodeMethodCall();
            call.setId(UUID.randomUUID().toString());
            call.setCallerId(callerSymbol.getId());
            call.setProvenance(EdgeProvenance.AST_EXTRACTION);
            call.setLine(node.getStartPoint().getRow() + 1);
            call.setColumn(node.getStartPoint().getColumn());

            for (int i = 0; i < node.getChildCount(); i++) {
                TSNode child = node.getChild(i);
                if (child == null) continue;
                if (child.isNamed()) {
                    call.setMethodName(nodeText(child, source));
                    if ("attribute".equals(child.getType())) {
                        TSNode attr = child.getChildByFieldName("attribute");
                        if (attr != null) {
                            call.setMethodName(nodeText(attr, source));
                        }
                        TSNode obj = child.getChildByFieldName("object");
                        if (obj != null) {
                            call.setContext(nodeText(obj, source));
                        }
                    }
                    break;
                }
            }

            if (call.getMethodName() != null) {
                result.getCalls().add(call);
            }
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            TSNode child = node.getChild(i);
            if (child != null) {
                String childType = child.getType();
                if ("function_definition".equals(childType) || "class_definition".equals(childType)) {
                    continue;
                }
                walkNodeForCalls(child, source, callerSymbol, result);
            }
        }
    }

    // ---- deterministic symbol identity ----

    /**
     * Per-analysis identity state. The occurrence map must not outlive one analysis: a reused
     * analyzer instance would otherwise hand out different ordinals for the same file.
     */
    private static final class AnalysisScope {
        private final String indexId;
        private final Map<String, Integer> keyOccurrences = new HashMap<>();

        private AnalysisScope(String indexId) {
            this.indexId = indexId;
        }
    }

    /**
     * Assigns the deterministic id, natural key and key version in one step. The key is built
     * exactly once, with the occurrence ordinal already resolved, so all three fields agree.
     */
    private void applySymbolIdentity(CodeSymbol symbol, AnalysisScope scope, CodeSymbolKind kind,
                                     String declaringTypeFqn, String memberName, List<String> params) {
        String owner = declaringTypeFqn == null ? "" : declaringTypeFqn;
        String name = memberName == null ? "" : memberName;
        List<String> parameterTypes = params == null ? Collections.emptyList() : params;

        int ordinal = nextOrdinal(scope, occurrenceKey(kind, owner, name, parameterTypes));
        SymbolKey key = SymbolKeyBuilder.create()
                .language(CodeLanguage.PYTHON)
                .kind(kind)
                .declaringTypeFqn(owner)
                .memberName(name)
                .params(parameterTypes)
                .occurrenceOrdinal(ordinal)
                .build();

        symbol.setId(SymbolIds.symbolId(scope.indexId, key));
        symbol.setSymbolKey(key.encode());
        symbol.setSymbolKeyVersion(1);
    }

    private String occurrenceKey(CodeSymbolKind kind, String declaringTypeFqn, String memberName,
                                 List<String> params) {
        StringBuilder sb = new StringBuilder(kind.name());
        appendOccurrenceField(sb, declaringTypeFqn);
        appendOccurrenceField(sb, memberName);
        sb.append('|').append(params.size());
        for (String param : params) {
            appendOccurrenceField(sb, param);
        }
        return sb.toString();
    }

    private static void appendOccurrenceField(StringBuilder sb, String value) {
        String text = value == null ? "" : value;
        sb.append('|').append(text.length()).append(':').append(text);
    }

    private int nextOrdinal(AnalysisScope scope, String baseKey) {
        return scope.keyOccurrences.merge(baseKey, 1, Integer::sum) - 1;
    }

    /**
     * Enclosing scope of a symbol: the parent symbol's qualified name when nested, otherwise the
     * module prefix derived from the project-relative file path (never the absolute path).
     */
    private String declaringScope(String modulePrefix, CodeSymbol parentSymbol) {
        return parentSymbol != null ? parentSymbol.getQualifiedName() : modulePrefix;
    }

    /**
     * Parameter type texts in declaration order, generics erased. Python parameters without an
     * annotation have an unknown type and contribute an empty entry so arity still matters.
     */
    private List<String> parameterTypeTexts(TSNode parameters, String source) {
        if (parameters == null) {
            return Collections.emptyList();
        }
        List<String> types = new ArrayList<>();
        for (int i = 0; i < parameters.getChildCount(); i++) {
            TSNode child = parameters.getChild(i);
            if (child == null || !child.isNamed()) {
                continue;
            }
            String type = child.getType();
            if ("typed_parameter".equals(type) || "typed_default_parameter".equals(type)) {
                TSNode annotation = child.getChildByFieldName("type");
                types.add(annotation == null ? "" : JvmNames.stripGenerics(nodeText(annotation, source)));
            } else if ("identifier".equals(type) || "default_parameter".equals(type)
                    || "list_splat_pattern".equals(type) || "dictionary_splat_pattern".equals(type)
                    || "tuple_pattern".equals(type)) {
                types.add("");
            }
            // keyword_separator / positional_separator are punctuation, not parameters
        }
        return types;
    }

    // ---- utility helpers ----

    private java.util.Optional<TSNode> getFirstChildByType(TSNode node, String type) {
        for (int i = 0; i < node.getChildCount(); i++) {
            TSNode child = node.getChild(i);
            if (child != null && type.equals(child.getType())) {
                return java.util.Optional.of(child);
            }
        }
        return java.util.Optional.empty();
    }

    private String buildQualifiedName(String modulePrefix, CodeSymbol parent, String name) {
        if (parent != null) {
            return parent.getQualifiedName() + "." + name;
        }
        if (modulePrefix != null && !modulePrefix.isEmpty()) {
            return modulePrefix + "." + name;
        }
        return name;
    }

    private CodeAccessModifier inferAccessModifier(String name) {
        if (name == null) return CodeAccessModifier.NO_MODIFIER;
        if (name.startsWith("__") && name.endsWith("__") && name.length() > 4) {
            return CodeAccessModifier.PUBLIC;
        }
        if (name.startsWith("_")) {
            return CodeAccessModifier.PRIVATE;
        }
        return CodeAccessModifier.PUBLIC;
    }

    private String pathToModuleName(String filePath) {
        if (filePath == null) return "";
        String module = filePath.replace('\\', '/');
        if (module.endsWith(".py")) {
            module = module.substring(0, module.length() - 3);
        }
        if (module.endsWith("/__init__")) {
            module = module.substring(0, module.length() - "/__init__".length());
        }
        module = module.replace('/', '.');
        while (module.startsWith(".")) {
            module = module.substring(1);
        }
        while (module.endsWith(".")) {
            module = module.substring(0, module.length() - 1);
        }
        return module;
    }

}
