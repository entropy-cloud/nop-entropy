/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.xlang.compile;

import io.nop.commons.lang.Null;
import io.nop.commons.type.StdDataType;
import io.nop.core.type.IGenericType;
import io.nop.core.type.IUnionType;
import io.nop.core.type.PredefinedGenericTypes;
import io.nop.core.type.impl.GenericFunctionTypeImpl;
import io.nop.core.type.impl.GenericUnionTypeImpl;
import io.nop.core.type.utils.GenericTypeHelper;
import io.nop.xlang.ast.ArrayBinding;
import io.nop.xlang.ast.ArrayElementBinding;
import io.nop.xlang.ast.ArrayExpression;
import io.nop.xlang.ast.ArrowFunctionExpression;
import io.nop.xlang.ast.AssertOpExpression;
import io.nop.xlang.ast.AssignmentExpression;
import io.nop.xlang.ast.AwaitExpression;
import io.nop.xlang.ast.BetweenOpExpression;
import io.nop.xlang.ast.BinaryExpression;
import io.nop.xlang.ast.BlockStatement;
import io.nop.xlang.ast.BraceExpression;
import io.nop.xlang.ast.BreakStatement;
import io.nop.xlang.ast.CallExpression;
import io.nop.xlang.ast.CastExpression;
import io.nop.xlang.ast.CatchClause;
import io.nop.xlang.ast.ChainExpression;
import io.nop.xlang.ast.CollectOutputExpression;
import io.nop.xlang.ast.CompareOpExpression;
import io.nop.xlang.ast.ConcatExpression;
import io.nop.xlang.ast.ContinueStatement;
import io.nop.xlang.ast.DeleteStatement;
import io.nop.xlang.ast.DoWhileStatement;
import io.nop.xlang.ast.EmptyStatement;
import io.nop.xlang.ast.EscapeOutputExpression;
import io.nop.xlang.ast.ExpressionStatement;
import io.nop.xlang.ast.ForInStatement;
import io.nop.xlang.ast.ForOfStatement;
import io.nop.xlang.ast.ForStatement;
import io.nop.xlang.ast.FunctionExpression;
import io.nop.xlang.ast.FunctionDeclaration;
import io.nop.xlang.ast.GenNodeAttrExpression;
import io.nop.xlang.ast.GenNodeExpression;
import io.nop.xlang.ast.Identifier;
import io.nop.xlang.ast.IfStatement;
import io.nop.xlang.ast.ImportDefaultSpecifier;
import io.nop.xlang.ast.ImportNamespaceSpecifier;
import io.nop.xlang.ast.InExpression;
import io.nop.xlang.ast.InstanceOfExpression;
import io.nop.xlang.ast.Literal;
import io.nop.xlang.ast.LogicalExpression;
import io.nop.xlang.ast.MemberExpression;
import io.nop.xlang.ast.NewExpression;
import io.nop.xlang.ast.ObjectBinding;
import io.nop.xlang.ast.ObjectExpression;
import io.nop.xlang.ast.ParameterDeclaration;
import io.nop.xlang.ast.Program;
import io.nop.xlang.ast.PropertyAssignment;
import io.nop.xlang.ast.PropertyBinding;
import io.nop.xlang.ast.RegExpLiteral;
import io.nop.xlang.ast.RestBinding;
import io.nop.xlang.ast.ReturnStatement;
import io.nop.xlang.ast.SequenceExpression;
import io.nop.xlang.ast.SpreadElement;
import io.nop.xlang.ast.SuperExpression;
import io.nop.xlang.ast.Statement;
import io.nop.xlang.ast.SwitchStatement;
import io.nop.xlang.ast.ClassDefinition;
import io.nop.xlang.ast.CustomExpression;
import io.nop.xlang.ast.EnumDeclaration;
import io.nop.xlang.ast.EnumMember;
import io.nop.xlang.ast.EvalExpression;
import io.nop.xlang.ast.ExportAllDeclaration;
import io.nop.xlang.ast.ExportDeclaration;
import io.nop.xlang.ast.ExportNamedDeclaration;
import io.nop.xlang.ast.FieldDeclaration;
import io.nop.xlang.ast.ForRangeStatement;
import io.nop.xlang.ast.ImportDeclaration;
import io.nop.xlang.ast.MacroExpression;
import io.nop.xlang.ast.TemplateExpression;
import io.nop.xlang.ast.TypeNameNode;
import io.nop.xlang.ast.SwitchCase;
import io.nop.xlang.ast.TemplateStringExpression;
import io.nop.xlang.ast.TemplateStringLiteral;
import io.nop.xlang.ast.TextOutputExpression;
import io.nop.xlang.ast.ThisExpression;
import io.nop.xlang.ast.ThrowStatement;
import io.nop.xlang.ast.TryStatement;
import io.nop.xlang.ast.TypeOfExpression;
import io.nop.xlang.ast.UnaryExpression;
import io.nop.xlang.ast.UpdateExpression;
import io.nop.xlang.ast.UsingStatement;
import io.nop.xlang.ast.VariableDeclaration;
import io.nop.xlang.ast.VariableDeclarator;
import io.nop.xlang.ast.WhileStatement;
import io.nop.xlang.ast.XLangASTNode;
import io.nop.xlang.ast.XLangASTProcessor;
import io.nop.xlang.ast.XLangOperator;
import io.nop.xlang.ast.Expression;

import java.util.ArrayList;
import java.util.HashMap;
import io.nop.core.reflect.bean.IBeanModel;
import io.nop.core.reflect.bean.IBeanPropertyModel;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.commons.text.regex.IRegex;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.xml.XNode;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;

public class TypeInferenceProcessor extends XLangASTProcessor<ReturnTypeInfo, TypeInferenceState> {

    private final TypeErrorCollector errors = new TypeErrorCollector();

    /**
     * 本地函数名 → [requiredArgCount, totalArgCount]（default params 使两者可不同；roadmap T5-c）
     */
    private final Map<String, int[]> functionArity = new HashMap<>();

    public TypeErrorCollector getErrors() {
        return errors;
    }

    @Override
    public ReturnTypeInfo processIfStatement(IfStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getTest(), context);
        TypeInferenceState s1 = context.newChild();

        // Collect narrowed types from condition for true branch
        Map<String, IGenericType> narrowedTypes = UnionTypeNarrower.collectNarrowedTypes(node.getTest(), true, context);
        s1.setNarrowedTypes(narrowedTypes);

        ReturnTypeInfo r1 = processAST(node.getConsequent(), s1);

        if (node.getAlternate() != null) {
            TypeInferenceState s2 = context.newChild();
            // Collect narrowed types from condition for false branch (negated)
            Map<String, IGenericType> narrowedTypesElse = UnionTypeNarrower.collectNarrowedTypes(node.getTest(), false, context);
            s2.setNarrowedTypes(narrowedTypesElse);
            ReturnTypeInfo r2 = processAST(node.getAlternate(), s2);
            mergeConditionalVariableTypes(context, s1, s2, true);
            r1 = union(r1, r2);
        } else {
            mergeConditionalVariableTypes(context, s1, null, false);
            r1 = union(r1, null);
        }

        return r1;
    }

    ReturnTypeInfo union(ReturnTypeInfo r1, ReturnTypeInfo r2) {
        if (r1 == null && r2 == null)
            return null;

        if (r1 == null) {
            r2.setOtherBranchNoReturn(true);
            return r2;
        }

        if (r2 == null) {
            r1.setOtherBranchNoReturn(true);
            return r1;
        }

        // 两个分支都有返回，合并类型
        IGenericType mergedType = mergeTypes(r1.getReturnType(), r2.getReturnType());

        ReturnTypeInfo result = new ReturnTypeInfo();
        result.setReturnType(mergedType);
        // 保留 return 语句标记，供顺序语句流的函数返回类型收集使用
        result.setReturnAST(r1.getReturnAST() != null ? r1.getReturnAST() : r2.getReturnAST());
        // 两个分支都返回，所以 otherBranchNoReturn = false (默认值)
        return result;
    }

    private IGenericType mergeTypes(IGenericType t1, IGenericType t2) {
        if (t1 == null && t2 == null)
            return PredefinedGenericTypes.ANY_TYPE;
        if (t1 == null)
            return t2;
        if (t2 == null)
            return t1;
        
        // 相同类型直接返回
        if (t1.equals(t2))
            return t1;
        
        String name1 = t1.getTypeName();
        String name2 = t2.getTypeName();
        if (name1 != null && name1.equals(name2))
            return t1;
        
        // 创建 Union 类型，展平已有的 union 类型并去重
        List<IGenericType> types = new ArrayList<>(2);
        Set<String> seen = new HashSet<>();
        flattenUnionTypes(t1, types, seen);
        flattenUnionTypes(t2, types, seen);

        if (types.isEmpty()) {
            return PredefinedGenericTypes.ANY_TYPE;
        }
        if (types.size() == 1) {
            return types.get(0);
        }
        return new GenericUnionTypeImpl(types);
    }

    private void flattenUnionTypes(IGenericType type, List<IGenericType> result, Set<String> seen) {
        if (type instanceof IUnionType) {
            for (IGenericType subType : ((IUnionType) type).getSubTypes()) {
                flattenUnionTypes(subType, result, seen);
            }
        } else {
            String typeName = type.getTypeName();
            if (typeName != null && !seen.contains(typeName)) {
                seen.add(typeName);
                result.add(type);
            }
        }
    }

    @Override
    public ReturnTypeInfo processLogicalExpression(LogicalExpression node, TypeInferenceState context) {
        ReturnTypeInfo r1 = processAST(node.getLeft(), context);
        // 右操作数在同一作用域中求值，使 && / || 右侧的赋值对外层可见
        ReturnTypeInfo r2 = processAST(node.getRight(), context);
        return union(r1, r2);
    }

    @Override
    public ReturnTypeInfo processProgram(Program node, TypeInferenceState context) {
        return processSequentialNodes(node.getBody(), context);
    }

    @Override
    public ReturnTypeInfo processIdentifier(Identifier node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType type = context.getVariableType(node.getName());
        if (type != null) {
            node.setReturnTypeInfo(type);
            ReturnTypeInfo info = new ReturnTypeInfo();
            info.setReturnType(type);
            return info;
        }
        return null;
    }

    @Override
    public ReturnTypeInfo processLiteral(Literal node, TypeInferenceState context) {
        IGenericType type = inferLiteralType(node);
        node.setReturnTypeInfo(type);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(type);
        return info;
    }

    private IGenericType inferLiteralType(Literal node) {
        Object value = node.getValue();
        if (value == null) {
            return PredefinedGenericTypes.NULL_TYPE;
        }
        if (value instanceof String) {
            return PredefinedGenericTypes.STRING_TYPE;
        }
        if (value instanceof Boolean) {
            return PredefinedGenericTypes.BOOLEAN_TYPE;
        }
        if (value instanceof Integer) {
            return PredefinedGenericTypes.INT_TYPE;
        }
        if (value instanceof Long) {
            return PredefinedGenericTypes.LONG_TYPE;
        }
        if (value instanceof Double || value instanceof Float) {
            return PredefinedGenericTypes.DOUBLE_TYPE;
        }
        if (value instanceof Number) {
            return PredefinedGenericTypes.NUMBER_TYPE;
        }
        return PredefinedGenericTypes.ANY_TYPE;
    }

    @Override
    public ReturnTypeInfo processTemplateStringLiteral(TemplateStringLiteral node, TypeInferenceState context) {
        node.setReturnTypeInfo(PredefinedGenericTypes.STRING_TYPE);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processRegExpLiteral(RegExpLiteral node, TypeInferenceState context) {
        IGenericType regexType = ReflectionManager.instance().buildRawType(IRegex.class);
        node.setReturnTypeInfo(regexType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(regexType);
        return info;
    }

    @Override
    public ReturnTypeInfo processBlockStatement(BlockStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        TypeInferenceState child = context.newChild();
        ReturnTypeInfo result = processSequentialNodes(node.getBody(), child);
        // 将 block 内对外层已有变量的赋值合并回外层作用域，避免赋值类型信息丢失
        mergeChildAssignments(context, child);
        return result;
    }

    @Override
    public ReturnTypeInfo processSwitchStatement(SwitchStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getDiscriminant(), context);

        ReturnTypeInfo result = null;
        if (node.getCases() != null) {
            for (SwitchCase switchCase : node.getCases()) {
                result = union(result, processAST(switchCase, context.newChild()));
            }
        }
        if (node.getDefaultCase() != null) {
            for (Statement stmt : node.getDefaultCase()) {
                ReturnTypeInfo info;
                if (stmt instanceof ExpressionStatement) {
                    info = processAST(((ExpressionStatement) stmt).getExpression(), context.newChild());
                } else {
                    info = processAST(stmt, context.newChild());
                }
                result = union(result, info);
            }
        }
        return result;
    }

    @Override
    public ReturnTypeInfo processEmptyStatement(EmptyStatement node, TypeInferenceState context) {
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processReturnStatement(ReturnStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo argInfo = processAST(node.getArgument(), context);
        IGenericType actualType = argInfo != null ? argInfo.getReturnType() : PredefinedGenericTypes.VOID_TYPE;
        IGenericType expectedType = context.getCurrentReturnType();
        if (expectedType != null && !isTypeCompatible(expectedType, actualType)) {
            errors.typeMismatch(node.getLocation(), expectedType, actualType);
        }

        node.setReturnTypeInfo(actualType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(actualType);
        info.setReturnAST(node.getArgument());
        return info;
    }

    @Override
    public ReturnTypeInfo processBreakStatement(BreakStatement node, TypeInferenceState context) {
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processContinueStatement(ContinueStatement node, TypeInferenceState context) {
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processSwitchCase(SwitchCase node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getTest(), context);
        ReturnTypeInfo info = null;
        TypeInferenceState child = context.newChild();
        for (Statement stmt : node.getConsequent()) {
            if (stmt instanceof ExpressionStatement) {
                info = union(info, processAST(((ExpressionStatement) stmt).getExpression(), child));
            } else {
                info = union(info, processAST(stmt, child));
            }
        }
        return info;
    }

    @Override
    public ReturnTypeInfo processThrowStatement(ThrowStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo argInfo = processAST(node.getArgument(), context);
        IGenericType resultType = argInfo != null ? argInfo.getReturnType() : PredefinedGenericTypes.ANY_TYPE;
        node.setReturnTypeInfo(resultType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processTryStatement(TryStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo blockInfo = processAST(node.getBlock(), context.newChild());
        ReturnTypeInfo catchInfo = processAST(node.getCatchHandler(), context.newChild());
        ReturnTypeInfo finalizerInfo = processAST(node.getFinalizer(), context.newChild());
        return union(union(blockInfo, catchInfo), finalizerInfo);
    }

    @Override
    public ReturnTypeInfo processCatchClause(CatchClause node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType catchType = getDeclaredType(node.getVarType());
        if (catchType == null) {
            catchType = PredefinedGenericTypes.ANY_TYPE;
        }

        TypeInferenceState catchState = context.newChild();
        if (node.getName() != null) {
            catchState.setVariableType(node.getName().getName(), catchType);
            node.getName().setReturnTypeInfo(catchType);
        }

        return processAST(node.getBody(), catchState);
    }

    @Override
    public ReturnTypeInfo processWhileStatement(WhileStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getTest(), context);
        TypeInferenceState loopState = context.newChild();
        ReturnTypeInfo bodyInfo = processLoopBody(node.getBody(), loopState);
        // 循环体可能执行多次，将其中对外层变量的赋值合并回外层（类型放宽）
        mergeChildAssignments(context, loopState);
        return bodyInfo;
    }

    @Override
    public ReturnTypeInfo processDoWhileStatement(DoWhileStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        TypeInferenceState loopState = context.newChild();
        ReturnTypeInfo bodyInfo = processLoopBody(node.getBody(), loopState);
        processAST(node.getTest(), loopState);
        // 循环体可能执行多次，将其中对外层变量的赋值合并回外层（类型放宽）
        mergeChildAssignments(context, loopState);
        return bodyInfo;
    }

    @Override
    public ReturnTypeInfo processVariableDeclaration(VariableDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo result = null;
        if (node.getDeclarators() != null) {
            for (VariableDeclarator declarator : node.getDeclarators()) {
                ReturnTypeInfo info = processAST(declarator, context);
                result = union(result, info);
            }
        }
        return result;
    }

    @Override
    public ReturnTypeInfo processForStatement(ForStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        TypeInferenceState loopState = context.newChild();
        processAST(node.getInit(), loopState);
        processAST(node.getTest(), loopState);
        ReturnTypeInfo bodyInfo = processLoopBody(node.getBody(), loopState);
        processAST(node.getUpdate(), loopState);
        // 循环体可能执行多次，将其中对外层变量的赋值合并回外层（类型放宽）
        mergeChildAssignments(context, loopState);
        return bodyInfo;
    }

    @Override
    public ReturnTypeInfo processForOfStatement(ForOfStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo rightInfo = processAST(node.getRight(), context);
        IGenericType rightType = rightInfo != null ? rightInfo.getReturnType() : null;

        TypeInferenceState loopState = context.newChild();
        IGenericType elementType = getSpreadElementType(rightType);
        bindLoopVariable(node.getLeft(), elementType, loopState);
        if (node.getIndex() != null) {
            loopState.setVariableType(node.getIndex().getName(), PredefinedGenericTypes.INT_TYPE);
            node.getIndex().setReturnTypeInfo(PredefinedGenericTypes.INT_TYPE);
        }

        ReturnTypeInfo bodyInfo = processAST(node.getBody(), loopState);
        mergeChildAssignments(context, loopState);
        return bodyInfo;
    }

    @Override
    public ReturnTypeInfo processForInStatement(ForInStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getRight(), context);

        TypeInferenceState loopState = context.newChild();
        bindLoopVariable(node.getLeft(), PredefinedGenericTypes.STRING_TYPE, loopState);
        if (node.getIndex() != null) {
            loopState.setVariableType(node.getIndex().getName(), PredefinedGenericTypes.INT_TYPE);
            node.getIndex().setReturnTypeInfo(PredefinedGenericTypes.INT_TYPE);
        }

        ReturnTypeInfo bodyInfo = processAST(node.getBody(), loopState);
        mergeChildAssignments(context, loopState);
        return bodyInfo;
    }

    @Override
    public ReturnTypeInfo processForRangeStatement(ForRangeStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        // 循环变量按区间端点/步长的数值提升确定类型，默认 int
        IGenericType varType = null;
        for (Expression bound : java.util.Arrays.asList(node.getBegin(), node.getEnd(), node.getStep())) {
            if (bound == null)
                continue;
            ReturnTypeInfo boundInfo = processAST(bound, context);
            IGenericType boundType = boundInfo != null ? boundInfo.getReturnType() : null;
            if (boundType != null && boundType.isNumericType()) {
                varType = varType == null ? boundType : promoteNumericTypes(varType, boundType);
            }
        }
        if (varType == null) {
            varType = PredefinedGenericTypes.INT_TYPE;
        }

        TypeInferenceState loopState = context.newChild();
        if (node.getVar() != null) {
            loopState.setVariableType(node.getVar().getName(), varType);
            node.getVar().setReturnTypeInfo(varType);
        }
        if (node.getIndex() != null) {
            loopState.setVariableType(node.getIndex().getName(), PredefinedGenericTypes.INT_TYPE);
            node.getIndex().setReturnTypeInfo(PredefinedGenericTypes.INT_TYPE);
        }

        ReturnTypeInfo bodyInfo = processAST(node.getBody(), loopState);
        mergeChildAssignments(context, loopState);
        return bodyInfo;
    }

    @Override
    public ReturnTypeInfo processEvalExpression(EvalExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getSource(), context);
        // eval 的返回类型在编译期不可知
        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processCustomExpression(CustomExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        // 自定义表达式由外部解释器求值，编译期保守返回 any
        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processTemplateExpression(TemplateExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        if (node.getExpressions() != null) {
            for (Expression expr : node.getExpressions()) {
                processAST(expr, context);
            }
        }

        // 模板表达式求值结果为字符串
        node.setReturnTypeInfo(PredefinedGenericTypes.STRING_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processMacroExpression(MacroExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getExpr(), context);
        // 宏展开结果在编译期不可知
        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processClassDefinition(ClassDefinition node, TypeInferenceState context) {
        if (context == null)
            return null;

        // 方法按函数声明路径推导并注册进作用域；字段按声明类型注册
        if (node.getMethods() != null) {
            for (FunctionDeclaration method : node.getMethods()) {
                processAST(method, context);
            }
        }
        if (node.getFields() != null) {
            for (FieldDeclaration field : node.getFields()) {
                processAST(field, context);
            }
        }
        if (node.getClassDefinitions() != null) {
            for (ClassDefinition inner : node.getClassDefinitions()) {
                processAST(inner, context);
            }
        }

        // 类定义本身不产生值；构造语义未实现，保持保守
        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processFieldDeclaration(FieldDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType fieldType = getDeclaredType(node.getType());
        if (fieldType == null) {
            fieldType = PredefinedGenericTypes.ANY_TYPE;
        }
        if (node.getName() != null) {
            context.setVariableType(node.getName().getName(), fieldType);
            node.getName().setReturnTypeInfo(fieldType);
        }

        node.setReturnTypeInfo(fieldType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(fieldType);
        return info;
    }

    @Override
    public ReturnTypeInfo processEnumDeclaration(EnumDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        // 无法从 AST 构造 resolved 枚举类型（ReflectionManager 只解析 Java 类），保守注册为 any
        if (node.getMembers() != null) {
            for (EnumMember member : node.getMembers()) {
                processAST(member, context);
            }
        }
        if (node.getName() != null) {
            context.setVariableType(node.getName().getName(), PredefinedGenericTypes.ANY_TYPE);
            node.getName().setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);
        }

        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processEnumMember(EnumMember node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo valueInfo = processAST(node.getValue(), context);
        IGenericType memberType = valueInfo != null ? valueInfo.getReturnType() : PredefinedGenericTypes.ANY_TYPE;

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(memberType);
        return info;
    }

    @Override
    public ReturnTypeInfo processImportDeclaration(ImportDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        // 递归 specifier，使已有的 ImportDefault/NamespaceSpecifier 覆写可达
        processAST(node.getSource(), context);
        if (node.getSpecifiers() != null) {
            for (XLangASTNode specifier : node.getSpecifiers()) {
                processAST(specifier, context);
            }
        }
        return null;
    }

    @Override
    public ReturnTypeInfo processExportDeclaration(ExportDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        return processAST(node.getDeclaration(), context);
    }

    @Override
    public ReturnTypeInfo processExportNamedDeclaration(ExportNamedDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getSource(), context);
        if (node.getSpecifiers() != null) {
            for (XLangASTNode specifier : node.getSpecifiers()) {
                processAST(specifier, context);
            }
        }
        return null;
    }

    @Override
    public ReturnTypeInfo processExportAllDeclaration(ExportAllDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getSource(), context);
        return null;
    }

    @Override
    public ReturnTypeInfo processImportAsDeclaration(io.nop.xlang.ast.ImportAsDeclaration node,
            TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getSource(), context);
        if (node.getLocal() != null) {
            ensureImportedLocalType(node.getLocal(), context);
        }
        return null;
    }

    @Override
    public ReturnTypeInfo processDeleteStatement(DeleteStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getArgument(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.BOOLEAN_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processChainExpression(ChainExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo exprInfo = processAST(node.getExpr(), context);
        IGenericType resultType = exprInfo != null ? exprInfo.getReturnType() : PredefinedGenericTypes.ANY_TYPE;
        node.setReturnTypeInfo(resultType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processThisExpression(ThisExpression node, TypeInferenceState context) {
        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processSuperExpression(SuperExpression node, TypeInferenceState context) {
        node.setReturnTypeInfo(PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.ANY_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processTemplateStringExpression(TemplateStringExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getId(), context);
        processAST(node.getValue(), context);

        node.setReturnTypeInfo(PredefinedGenericTypes.STRING_TYPE);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processArrayExpression(ArrayExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType elementType = null;
        if (node.getElements() != null) {
            for (XLangASTNode element : node.getElements()) {
                IGenericType currentType;
                if (element instanceof SpreadElement) {
                    ReturnTypeInfo spreadInfo = processAST(((SpreadElement) element).getArgument(), context);
                    currentType = getSpreadElementType(spreadInfo != null ? spreadInfo.getReturnType() : null);
                } else {
                    ReturnTypeInfo elementInfo = processAST(element, context);
                    currentType = elementInfo != null ? elementInfo.getReturnType() : null;
                }
                elementType = mergeTypes(elementType, currentType);
            }
        }

        if (elementType == null) {
            elementType = PredefinedGenericTypes.ANY_TYPE;
        }

        IGenericType listType = GenericTypeHelper.buildListType(elementType);
        node.setReturnTypeInfo(listType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(listType);
        return info;
    }

    @Override
    public ReturnTypeInfo processObjectExpression(ObjectExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType valueType = null;
        boolean preciseMap = true;
        if (node.getProperties() != null) {
            for (XLangASTNode prop : node.getProperties()) {
                if (prop instanceof SpreadElement) {
                    preciseMap = false;
                    ReturnTypeInfo spreadInfo = processAST(((SpreadElement) prop).getArgument(), context);
                    valueType = mergeTypes(valueType, getMapSpreadValueType(spreadInfo != null ? spreadInfo.getReturnType() : null));
                    continue;
                }

                if (!(prop instanceof PropertyAssignment)) {
                    preciseMap = false;
                    processAST(prop, context);
                    valueType = mergeTypes(valueType, PredefinedGenericTypes.ANY_TYPE);
                    continue;
                }

                PropertyAssignment assign = (PropertyAssignment) prop;
                processAST(assign.getKey(), context);
                ReturnTypeInfo propInfo = processAST(assign.getValue(), context);
                valueType = mergeTypes(valueType, propInfo != null ? propInfo.getReturnType() : null);
                if (assign.getComputed()) {
                    preciseMap = false;
                }
            }
        }

        if (valueType == null) {
            valueType = PredefinedGenericTypes.ANY_TYPE;
        }

        if (!preciseMap) {
            valueType = mergeTypes(valueType, PredefinedGenericTypes.ANY_TYPE);
        }

        IGenericType mapType = GenericTypeHelper.buildMapType(valueType);
        node.setReturnTypeInfo(mapType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(mapType);
        return info;
    }

    @Override
    public ReturnTypeInfo processPropertyAssignment(PropertyAssignment node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getKey(), context);
        return processAST(node.getValue(), context);
    }

    @Override
    public ReturnTypeInfo processParameterDeclaration(ParameterDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType paramType = getDeclaredType(node.getType());
        ReturnTypeInfo initInfo = null;
        if (node.getInitializer() != null) {
            initInfo = processAST(node.getInitializer(), context);
        }
        if (paramType == null && initInfo != null) {
            paramType = initInfo.getReturnType();
        }
        if (paramType == null) {
            paramType = PredefinedGenericTypes.ANY_TYPE;
        }

        if (node.getName() instanceof Identifier) {
            Identifier id = (Identifier) node.getName();
            context.setVariableType(id.getName(), paramType);
            id.setReturnTypeInfo(paramType);
        }

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(paramType);
        return info;
    }

    @Override
    public ReturnTypeInfo processFunctionDeclaration(FunctionDeclaration node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType functionType = inferFunctionType(node, context);
        node.setReturnTypeInfo(functionType);
        if (node.getName() != null) {
            context.setVariableType(node.getName().getName(), functionType);
            node.getName().setReturnTypeInfo(functionType);
        }

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(functionType);
        return info;
    }

    @Override
    public ReturnTypeInfo processArrowFunctionExpression(ArrowFunctionExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType functionType = inferFunctionType(node, context);
        node.setReturnTypeInfo(functionType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(functionType);
        return info;
    }

    @Override
    public ReturnTypeInfo processUnaryExpression(UnaryExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo argInfo = processAST(node.getArgument(), context);
        IGenericType argType = argInfo != null ? argInfo.getReturnType() : null;
        IGenericType resultType = inferUnaryType(node.getOperator(), argType);
        node.setReturnTypeInfo(resultType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processUpdateExpression(UpdateExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo argInfo = processAST(node.getArgument(), context);
        IGenericType currentType = argInfo != null ? argInfo.getReturnType() : null;
        IGenericType resultType = inferUpdateType(currentType);

        if (node.getArgument() instanceof Identifier) {
            Identifier id = (Identifier) node.getArgument();
            context.setVariableType(id.getName(), resultType);
            id.setReturnTypeInfo(resultType);
        }

        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processBinaryExpression(BinaryExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo leftInfo = processAST(node.getLeft(), context);
        ReturnTypeInfo rightInfo = processAST(node.getRight(), context);

        IGenericType leftType = leftInfo != null ? leftInfo.getReturnType() : null;
        IGenericType rightType = rightInfo != null ? rightInfo.getReturnType() : null;

        IGenericType resultType = inferBinaryType(node.getOperator(), leftType, rightType);
        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    private IGenericType inferBinaryType(XLangOperator op, IGenericType left, IGenericType right) {
        if (left == null || right == null) {
            return PredefinedGenericTypes.ANY_TYPE;
        }

        if (op == XLangOperator.ADD) {
            if (isStringType(left) || isStringType(right)) {
                return PredefinedGenericTypes.STRING_TYPE;
            }
            if (left.isNumericType() && right.isNumericType()) {
                return promoteNumericTypes(left, right);
            }
            return PredefinedGenericTypes.ANY_TYPE;
        }

        if (op == XLangOperator.MINUS || op == XLangOperator.DIVIDE || op == XLangOperator.MULTIPLY || op == XLangOperator.MOD) {
            if (left.isNumericType() && right.isNumericType()) {
                return promoteNumericTypes(left, right);
            }
            return PredefinedGenericTypes.ANY_TYPE;
        }

        if (op == XLangOperator.LT || op == XLangOperator.LE || op == XLangOperator.GT || op == XLangOperator.GE
                || op == XLangOperator.EQ || op == XLangOperator.NE) {
            return PredefinedGenericTypes.BOOLEAN_TYPE;
        }

        if (op == XLangOperator.AND || op == XLangOperator.OR) {
            return PredefinedGenericTypes.BOOLEAN_TYPE;
        }

        return PredefinedGenericTypes.ANY_TYPE;
    }

    private boolean isStringType(IGenericType type) {
        if (type == PredefinedGenericTypes.STRING_TYPE) {
            return true;
        }
        if (type == null) {
            return false;
        }
        String typeName = type.getTypeName();
        return "string".equals(typeName) || "java.lang.String".equals(typeName);
    }

    private IGenericType promoteNumericTypes(IGenericType a, IGenericType b) {
        if (a == PredefinedGenericTypes.DOUBLE_TYPE || b == PredefinedGenericTypes.DOUBLE_TYPE) {
            return PredefinedGenericTypes.DOUBLE_TYPE;
        }
        if (a == PredefinedGenericTypes.FLOAT_TYPE || b == PredefinedGenericTypes.FLOAT_TYPE) {
            return PredefinedGenericTypes.FLOAT_TYPE;
        }
        if (a == PredefinedGenericTypes.LONG_TYPE || b == PredefinedGenericTypes.LONG_TYPE) {
            return PredefinedGenericTypes.LONG_TYPE;
        }
        return PredefinedGenericTypes.INT_TYPE;
    }

    private IGenericType inferUnaryType(XLangOperator op, IGenericType argType) {
        if (op == XLangOperator.NOT) {
            return PredefinedGenericTypes.BOOLEAN_TYPE;
        }
        if (op == XLangOperator.ADD || op == XLangOperator.MINUS || op == XLangOperator.BIT_NOT) {
            if (argType != null && argType.isNumericType()) {
                return argType;
            }
            return PredefinedGenericTypes.NUMBER_TYPE;
        }
        return argType != null ? argType : PredefinedGenericTypes.ANY_TYPE;
    }

    private IGenericType inferUpdateType(IGenericType argType) {
        if (argType != null && argType.isNumericType()) {
            return argType;
        }
        return PredefinedGenericTypes.NUMBER_TYPE;
    }

    @Override
    public ReturnTypeInfo processInExpression(InExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getLeft(), context);
        processAST(node.getRight(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.BOOLEAN_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processExpressionStatement(ExpressionStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo info = processAST(node.getExpression(), context);
        // 普通表达式语句的值不计入外层函数返回类型，但 return 标记需要透传
        // （例如语句位置上的 switch/if 内部含有 return 语句）
        if (info != null && info.getReturnAST() != null) {
            return info;
        }
        return null;
    }

    @Override
    public ReturnTypeInfo processAssignmentExpression(AssignmentExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo rightInfo = processAST(node.getRight(), context);
        IGenericType rightType = rightInfo != null ? rightInfo.getReturnType() : PredefinedGenericTypes.ANY_TYPE;
        IGenericType resultType = rightType;

        Expression left = node.getLeft();
        if (left instanceof Identifier) {
            Identifier id = (Identifier) left;
            IGenericType currentType = context.getVariableType(id.getName());
            if (node.getOperator() != XLangOperator.ASSIGN && currentType != null) {
                resultType = inferBinaryType(getBinaryOperatorForAssignment(node.getOperator()), currentType, rightType);
            }
            if (resultType == null) {
                resultType = PredefinedGenericTypes.ANY_TYPE;
            }
            context.setVariableType(id.getName(), resultType);
            id.setReturnTypeInfo(resultType);
        } else if (left instanceof MemberExpression) {
            processMemberExpression((MemberExpression) left, context);
        } else {
            processAST(left, context);
        }

        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processMemberExpression(MemberExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo objInfo = processAST(node.getObject(), context);
        IGenericType objType = objInfo != null ? objInfo.getReturnType() : null;

        IGenericType resultType = PredefinedGenericTypes.ANY_TYPE;

        if (objType != null) {
            Expression prop = node.getProperty();
            if (prop instanceof Identifier) {
                String propName = ((Identifier) prop).getName();
                resultType = inferMemberType(objType, propName);
            } else if (prop != null) {
                // computed property：list[i] → 元素类型，map[k] → 值类型，string[i] → string
                processAST(prop, context);
                if (objType.isListLike()) {
                    resultType = objType.getComponentType() != null ? objType.getComponentType()
                            : PredefinedGenericTypes.ANY_TYPE;
                } else if (objType.isMapLike()) {
                    IGenericType valueType = objType.getMapValueType();
                    resultType = valueType != null ? valueType : PredefinedGenericTypes.ANY_TYPE;
                } else if (isStringType(objType)) {
                    resultType = PredefinedGenericTypes.STRING_TYPE;
                }
            }
        }

        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    private IGenericType inferMemberType(IGenericType objType, String propName) {
        if (objType.isListLike()) {
            if ("length".equals(propName)) {
                return PredefinedGenericTypes.INT_TYPE;
            }
            if ("size".equals(propName)) {
                return PredefinedGenericTypes.INT_TYPE;
            }
            return objType.getComponentType();
        }

        if (objType.isMapLike()) {
            if ("size".equals(propName) || "length".equals(propName)) {
                return PredefinedGenericTypes.INT_TYPE;
            }
            IGenericType valueType = objType.getMapValueType();
            return valueType != null ? valueType : PredefinedGenericTypes.ANY_TYPE;
        }

        if (objType == PredefinedGenericTypes.STRING_TYPE) {
            if ("length".equals(propName)) {
                return PredefinedGenericTypes.INT_TYPE;
            }
        }

        // Use ReflectionManager with caching for class member access
        if (objType.isResolved() && objType.getRawClass() != null) {
            Class<?> rawClass = objType.getRawClass();
            IClassModel classModel = ReflectionManager.instance().getClassModel(rawClass);
            
            // Try bean property first (handles getter methods)
            IBeanModel beanModel = classModel.getBeanModel();
            if (beanModel != null) {
                IBeanPropertyModel propModel = beanModel.getPropertyModel(propName);
                if (propModel != null && propModel.getType() != null) {
                    return propModel.getType();
                }
            }
            
            // Try public field
            io.nop.core.reflect.IFieldModel fieldModel = classModel.getField(propName);
            if (fieldModel != null) {
                return fieldModel.getType();
            }
        }

        return PredefinedGenericTypes.ANY_TYPE;
    }

    @Override
    public ReturnTypeInfo processVariableDeclarator(VariableDeclarator node, TypeInferenceState context) {
        if (context == null)
            return null;

        // Process initializer
        ReturnTypeInfo initInfo = null;
        if (node.getInit() != null) {
            initInfo = processAST(node.getInit(), context);
        }

        // Determine variable type
        IGenericType varType = null;
        IGenericType initType = initInfo != null ? initInfo.getReturnType() : null;

        // Check explicit type annotation
        if (node.getVarType() != null && node.getVarType().getTypeInfo() != null) {
            varType = node.getVarType().getTypeInfo();
            
            // Check type compatibility between explicit type and initializer type
            if (initType != null && !isTypeCompatible(varType, initType)) {
                errors.typeMismatch(node.getLocation(), varType, initType);
            }
        } else if (initType != null) {
            // Infer from initializer
            varType = initType;
        }

        if (varType == null) {
            varType = PredefinedGenericTypes.ANY_TYPE;
        }

        // Register variable in scope
        XLangASTNode id = node.getId();
        if (id instanceof Identifier) {
            Identifier idNode = (Identifier) id;
            context.setVariableType(idNode.getName(), varType);
            idNode.setReturnTypeInfo(varType);
        } else {
            bindPatternType(id, varType, context);
        }

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(varType);
        return union(info, initInfo);
    }

    private boolean isTypeCompatible(IGenericType expectedType, IGenericType actualType) {
        if (expectedType == null || actualType == null) {
            return true;
        }
        if (expectedType.isAnyType() || actualType.isAnyType()) {
            return true;
        }
        if (isNormalizedCompatible(expectedType, actualType)) {
            return true;
        }
        return actualType.isAssignableTo(expectedType);
    }

    /**
     * 归一化兼容规则（roadmap T5-a/b）：在 rawClass 比较之外补充装箱/NULL/union 归一化。
     * 只增加合法兼容判定（收紧推导精度），不删除或放宽既有检查。
     */
    private boolean isNormalizedCompatible(IGenericType expectedType, IGenericType actualType) {
        // void 与 Void 装箱归一（DSL 声明 void 期望 vs 实际返回 java.lang.Void，及其反向）
        if (isVoidLike(expectedType) && isVoidLike(actualType)) {
            return true;
        }

        // null 字面量可赋任何非 primitive 期望类型（NULL 可能是 NULL_TYPE，也可能是
        // rawClass/typeName 为 io.nop.commons.lang.Null 的 class type，多种形态都覆盖）
        if (!isPrimitiveType(expectedType) && isNullLike(actualType)) {
            return true;
        }

        // union 实际类型按成员逐一判定（运行时取其中一员）；Null 成员由上一条规则覆盖
        if (actualType instanceof IUnionType) {
            for (IGenericType subType : ((IUnionType) actualType).getSubTypes()) {
                if (isTypeCompatible(expectedType, subType)) {
                    return true;
                }
            }
            return false;
        }

        // primitive 期望 vs 包装类实际（及其反向）的装箱归一
        return isBoxCompatible(expectedType, actualType);
    }

    private boolean isPrimitiveType(IGenericType type) {
        if (type.isPrimitive()) {
            return true;
        }
        Class<?> rawClass = type.getRawClass();
        return rawClass != null && rawClass != Object.class && rawClass.isPrimitive();
    }

    private boolean isVoidLike(IGenericType type) {
        if (type.isVoidType() || type.getStdDataType() == StdDataType.VOID) {
            return true;
        }
        Class<?> rawClass = type.getRawClass();
        if (rawClass == void.class || rawClass == Void.class) {
            return true;
        }
        String rawTypeName = type.getRawTypeName();
        return "void".equals(rawTypeName) || "java.lang.Void".equals(rawTypeName);
    }

    private boolean isNullLike(IGenericType type) {
        if (type.getStdDataType() == StdDataType.NULL) {
            return true;
        }
        Class<?> rawClass = type.getRawClass();
        if (rawClass == Null.class) {
            return true;
        }
        return Null.class.getName().equals(type.getRawTypeName());
    }

    private boolean isBoxCompatible(IGenericType expectedType, IGenericType actualType) {
        Class<?> expectedClass = expectedType.getRawClass();
        Class<?> actualClass = actualType.getRawClass();
        if (expectedClass == null || actualClass == null) {
            return false;
        }
        if (expectedClass.isPrimitive()) {
            return boxClass(expectedClass) == actualClass;
        }
        if (actualClass.isPrimitive()) {
            return boxClass(actualClass) == expectedClass;
        }
        return false;
    }

    private Class<?> boxClass(Class<?> primitiveClass) {
        if (primitiveClass == boolean.class) return Boolean.class;
        if (primitiveClass == int.class) return Integer.class;
        if (primitiveClass == long.class) return Long.class;
        if (primitiveClass == double.class) return Double.class;
        if (primitiveClass == float.class) return Float.class;
        if (primitiveClass == short.class) return Short.class;
        if (primitiveClass == byte.class) return Byte.class;
        if (primitiveClass == char.class) return Character.class;
        if (primitiveClass == void.class) return Void.class;
        return primitiveClass;
    }

    @Override
    public ReturnTypeInfo processCallExpression(CallExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo calleeInfo = processAST(node.getCallee(), context);

        // Process arguments
        List<Expression> args = node.getArguments();
        List<IGenericType> argTypes = new ArrayList<>();
        if (args != null) {
            for (Expression arg : args) {
                processAST(arg, context);
                argTypes.add(arg.getReturnTypeInfo() != null ? arg.getReturnTypeInfo()
                        : PredefinedGenericTypes.ANY_TYPE);
            }
        }

        // Infer return type from callee
        IGenericType returnType = null;
        if (calleeInfo != null) {
            IGenericType calleeType = calleeInfo.getReturnType();
            if (calleeType != null && calleeType.isFunction()) {
                returnType = calleeType.getFuncReturnType();
                List<IGenericType> paramTypes = calleeType.getFuncArgTypes();

                String calleeName = node.getCallee() instanceof Identifier
                        ? ((Identifier) node.getCallee()).getName() : null;
                validateCallArguments(node, calleeType, paramTypes, argTypes, calleeName);

                // Generic type inference
                if (returnType != null && returnType.containsTypeVariable()) {
                    Map<String, IGenericType> typeArgs = GenericTypeInferencer.inferTypeArguments(
                            calleeType.getTypeParameters(), paramTypes, argTypes, errors);
                    returnType = GenericTypeInferencer.applyTypeArguments(returnType, typeArgs);
                }
            }
        }

        if (returnType == null) {
            returnType = PredefinedGenericTypes.ANY_TYPE;
        }

        node.setReturnTypeInfo(returnType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(returnType);
        return info;
    }

    /**
     * 校验调用实参的个数与类型兼容性。 校验结果只进 TypeErrorCollector（advisory），不影响返回类型推导。
     */
    private void validateCallArguments(CallExpression node, IGenericType calleeType,
            List<IGenericType> paramTypes, List<IGenericType> argTypes) {
        validateCallArguments(node, calleeType, paramTypes, argTypes, null);
    }

    /**
     * @param funcName 已登记的本地函数名（可为 null）；用于查 arity 区间以计入 default params（roadmap T5-c）
     */
    private void validateCallArguments(CallExpression node, IGenericType calleeType,
            List<IGenericType> paramTypes, List<IGenericType> argTypes, String funcName) {
        if (paramTypes == null) {
            return;
        }

        if (paramTypes.size() != argTypes.size()) {
            // default params：允许 [required, total] 区间内的实参个数
            int[] arity = funcName != null ? functionArity.get(funcName) : null;
            if (arity != null && argTypes.size() >= arity[0] && argTypes.size() <= arity[1]) {
                return;
            }
            errors.incompatibleTypes(node.getLocation(), "function type " + calleeType.getTypeName()
                    + " expects " + paramTypes.size() + " arguments but got " + argTypes.size());
            return;
        }

        for (int i = 0; i < paramTypes.size(); i++) {
            IGenericType paramType = paramTypes.get(i);
            IGenericType argType = argTypes.get(i);
            // 含类型变量的形参是推导目标，不做兼容性判定
            if (paramType == null || paramType.containsTypeVariable()) {
                continue;
            }
            if (!isTypeCompatible(paramType, argType)) {
                errors.typeMismatch(node.getLocation(), paramType, argType);
            }
        }
    }

    @Override
    public ReturnTypeInfo processNewExpression(NewExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        if (node.getArguments() != null) {
            for (Expression arg : node.getArguments()) {
                processAST(arg, context);
            }
        }

        IGenericType resultType = getDeclaredType(node.getCallee());
        if (resultType == null) {
            resultType = resolveNamedTypeByName(node.getCallee());
        }
        if (resultType == null) {
            resultType = PredefinedGenericTypes.ANY_TYPE;
        }

        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    /**
     * callee 为 NamedTypeNode 且未携带已解析 typeInfo 时，按类型名经 ReflectionManager 解析 raw type。
     * 解析失败（非 Java 类名）保持 null（调用方退回 ANY）。
     */
    private IGenericType resolveNamedTypeByName(io.nop.xlang.ast.NamedTypeNode typeNode) {
        if (!(typeNode instanceof TypeNameNode)) {
            return null;
        }
        String typeName = ((TypeNameNode) typeNode).getTypeName();
        if (typeName == null) {
            return null;
        }
        try {
            io.nop.core.reflect.IClassModel classModel = io.nop.core.reflect.ReflectionManager.instance()
                    .loadClassModel(typeName);
            return classModel != null ? classModel.getType() : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public ReturnTypeInfo processSpreadElement(SpreadElement node, TypeInferenceState context) {
        if (context == null)
            return null;

        return processAST(node.getArgument(), context);
    }

    @Override
    public ReturnTypeInfo processSequenceExpression(SequenceExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo result = null;
        if (node.getExpressions() != null) {
            for (Expression expr : node.getExpressions()) {
                result = processAST(expr, context);
            }
        }

        IGenericType resultType = result != null ? result.getReturnType() : PredefinedGenericTypes.ANY_TYPE;
        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processConcatExpression(ConcatExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        if (node.getExpressions() != null) {
            for (Expression expr : node.getExpressions()) {
                processAST(expr, context);
            }
        }

        node.setReturnTypeInfo(PredefinedGenericTypes.STRING_TYPE);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processBraceExpression(BraceExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo exprInfo = processAST(node.getExpr(), context);
        IGenericType resultType = exprInfo != null ? exprInfo.getReturnType() : PredefinedGenericTypes.ANY_TYPE;
        node.setReturnTypeInfo(resultType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processObjectBinding(ObjectBinding node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo result = null;
        if (node.getProperties() != null) {
            for (PropertyBinding property : node.getProperties()) {
                result = union(result, processAST(property, context));
            }
        }
        result = union(result, processAST(node.getRestBinding(), context));
        return result;
    }

    @Override
    public ReturnTypeInfo processPropertyBinding(PropertyBinding node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo initInfo = processAST(node.getInitializer(), context);
        IGenericType type = resolveBindingType(node.getIdentifier(), initInfo, context);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(type);
        return union(info, initInfo);
    }

    @Override
    public ReturnTypeInfo processRestBinding(RestBinding node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo initInfo = processAST(node.getInitializer(), context);
        IGenericType type = resolveBindingType(node.getIdentifier(), initInfo, context);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(type);
        return union(info, initInfo);
    }

    @Override
    public ReturnTypeInfo processArrayBinding(ArrayBinding node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo result = null;
        if (node.getElements() != null) {
            for (ArrayElementBinding element : node.getElements()) {
                result = union(result, processAST(element, context));
            }
        }
        result = union(result, processAST(node.getRestBinding(), context));
        return result;
    }

    @Override
    public ReturnTypeInfo processArrayElementBinding(ArrayElementBinding node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo initInfo = processAST(node.getInitializer(), context);
        IGenericType type = resolveBindingType(node.getIdentifier(), initInfo, context);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(type);
        return union(info, initInfo);
    }

    @Override
    public ReturnTypeInfo processImportDefaultSpecifier(ImportDefaultSpecifier node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType type = ensureImportedLocalType(node.getLocal(), context);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(type);
        return info;
    }

    @Override
    public ReturnTypeInfo processImportNamespaceSpecifier(ImportNamespaceSpecifier node, TypeInferenceState context) {
        if (context == null)
            return null;

        IGenericType type = ensureImportedLocalType(node.getLocal(), context);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(type);
        return info;
    }

    @Override
    public ReturnTypeInfo processAwaitExpression(AwaitExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        ReturnTypeInfo argInfo = processAST(node.getArgument(), context);
        IGenericType resultType = argInfo != null ? argInfo.getReturnType() : PredefinedGenericTypes.ANY_TYPE;
        node.setReturnTypeInfo(resultType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processUsingStatement(UsingStatement node, TypeInferenceState context) {
        if (context == null)
            return null;

        TypeInferenceState usingState = context.newChild();
        ReturnTypeInfo varsInfo = processAST(node.getVars(), usingState);
        ReturnTypeInfo bodyInfo = processAST(node.getBody(), usingState);
        return union(varsInfo, bodyInfo);
    }

    @Override
    public ReturnTypeInfo processTextOutputExpression(TextOutputExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        node.setReturnTypeInfo(PredefinedGenericTypes.VOID_TYPE);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processEscapeOutputExpression(EscapeOutputExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getText(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.VOID_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processCollectOutputExpression(CollectOutputExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getBody(), context);

        IGenericType resultType = inferCollectOutputType(node.getOutputMode());
        node.setReturnTypeInfo(resultType);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    @Override
    public ReturnTypeInfo processCompareOpExpression(CompareOpExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getLeft(), context);
        processAST(node.getRight(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.BOOLEAN_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processAssertOpExpression(AssertOpExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getValue(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.BOOLEAN_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processBetweenOpExpression(BetweenOpExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getValue(), context);
        processAST(node.getMin(), context);
        processAST(node.getMax(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.BOOLEAN_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processGenNodeExpression(GenNodeExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getTagName(), context);
        processAST(node.getExtAttrs(), context);
        if (node.getAttrs() != null) {
            for (GenNodeAttrExpression attr : node.getAttrs()) {
                processAST(attr, context);
            }
        }
        processAST(node.getBody(), context);

        node.setReturnTypeInfo(PredefinedGenericTypes.VOID_TYPE);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processGenNodeAttrExpression(GenNodeAttrExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getValue(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.VOID_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.VOID_TYPE);
        return info;
    }


    @Override
    public ReturnTypeInfo processTypeOfExpression(TypeOfExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getArgument(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.STRING_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processInstanceOfExpression(InstanceOfExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getValue(), context);
        node.setReturnTypeInfo(PredefinedGenericTypes.BOOLEAN_TYPE);

        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);
        return info;
    }

    @Override
    public ReturnTypeInfo processCastExpression(CastExpression node, TypeInferenceState context) {
        if (context == null)
            return null;

        processAST(node.getValue(), context);
        IGenericType resultType = getDeclaredType(node.getAsType());
        if (resultType == null) {
            resultType = PredefinedGenericTypes.ANY_TYPE;
        }

        node.setReturnTypeInfo(resultType);
        ReturnTypeInfo info = new ReturnTypeInfo();
        info.setReturnType(resultType);
        return info;
    }

    private ReturnTypeInfo processSequentialNodes(List<? extends XLangASTNode> nodes, TypeInferenceState context) {
        if (context == null || nodes == null) {
            return null;
        }

        ReturnTypeInfo result = null;
        for (XLangASTNode child : nodes) {
            ReturnTypeInfo info = processAST(child, context);
            // 只收集 return 语句产生的类型，普通语句的表达式值不计入函数返回类型
            if (info != null && info.getReturnAST() != null) {
                result = union(result, info);
            }
        }
        return result;
    }

    /**
     * 将 child 作用域中对外层已有变量的赋值合并回 target 作用域。 用于 block 语句与循环体的类型放宽
     * （widening），避免内层赋值的类型信息在作用域结束后丢失。
     */
    private void mergeChildAssignments(TypeInferenceState target, TypeInferenceState child) {
        if (target == null || child == null) {
            return;
        }
        for (Map.Entry<String, IGenericType> entry : child.getLocalVariableTypes().entrySet()) {
            String name = entry.getKey();
            // 只回写外层已声明的变量，避免把内层新声明泄漏到外层
            if (target.hasVariable(name)) {
                IGenericType baseType = target.getVariableType(name);
                IGenericType merged = mergeTypes(baseType, entry.getValue());
                target.setVariableType(name, merged != null ? merged : PredefinedGenericTypes.ANY_TYPE);
            }
        }
    }

    private IGenericType inferCollectOutputType(io.nop.xlang.ast.XLangOutputMode outputMode) {
        if (outputMode == null) {
            return PredefinedGenericTypes.STRING_TYPE;
        }
        switch (outputMode) {
            case node:
                return ReflectionManager.instance().buildRawType(XNode.class);
            case sql:
                return ReflectionManager.instance().buildRawType(SQL.class);
            case xjson:
                return PredefinedGenericTypes.ANY_TYPE;
            default:
                return PredefinedGenericTypes.STRING_TYPE;
        }
    }

    private ReturnTypeInfo processLoopBody(Expression body, TypeInferenceState loopState) {
        if (body == null || loopState == null) {
            return null;
        }
        return processAST(body, loopState);
    }

    private void mergeConditionalVariableTypes(TypeInferenceState target, TypeInferenceState branch1,
                                               TypeInferenceState branch2, boolean hasElseBranch) {
        if (target == null || branch1 == null) {
            return;
        }

        Map<String, IGenericType> baseTypes = target.getAllVariableTypes();
        Set<String> names = new HashSet<>();
        names.addAll(branch1.getLocalVariableTypes().keySet());
        if (branch2 != null) {
            names.addAll(branch2.getLocalVariableTypes().keySet());
        }

        for (String name : names) {
            IGenericType baseType = baseTypes.get(name);
            IGenericType type1 = branch1.hasLocalVariable(name) ? branch1.getLocalVariableTypes().get(name) : baseType;
            IGenericType type2;
            if (branch2 != null) {
                type2 = branch2.hasLocalVariable(name) ? branch2.getLocalVariableTypes().get(name) : baseType;
            } else if (!hasElseBranch) {
                type2 = baseType;
            } else {
                type2 = null;
            }

            IGenericType mergedType;
            if (type2 == null && hasElseBranch) {
                // 有 else 分支但变量只在 then 分支赋值且无外层声明：else 路径上变量可能未定义，并入 null 语义
                mergedType = mergeTypes(type1, PredefinedGenericTypes.NULL_TYPE);
            } else {
                mergedType = mergeTypes(type1, type2);
            }
            target.setVariableType(name, mergedType != null ? mergedType : PredefinedGenericTypes.ANY_TYPE);
        }
    }

    private XLangOperator getBinaryOperatorForAssignment(XLangOperator op) {
        if (op == null) {
            return null;
        }
        switch (op) {
            case SELF_ASSIGN_ADD:
                return XLangOperator.ADD;
            case SELF_ASSIGN_MINUS:
                return XLangOperator.MINUS;
            case SELF_ASSIGN_MULTI:
                return XLangOperator.MULTIPLY;
            case SELF_ASSIGN_DIV:
                return XLangOperator.DIVIDE;
            case SELF_ASSIGN_MOD:
                return XLangOperator.MOD;
            default:
                return op;
        }
    }

    private IGenericType getSpreadElementType(IGenericType spreadType) {
        if (spreadType == null) {
            return PredefinedGenericTypes.ANY_TYPE;
        }
        if (spreadType.isArray() || spreadType.isListLike()) {
            return spreadType.getComponentType();
        }
        return PredefinedGenericTypes.ANY_TYPE;
    }

    private IGenericType getMapSpreadValueType(IGenericType spreadType) {
        if (spreadType == null) {
            return PredefinedGenericTypes.ANY_TYPE;
        }
        if (spreadType.isMapLike()) {
            IGenericType valueType = spreadType.getMapValueType();
            return valueType != null ? valueType : PredefinedGenericTypes.ANY_TYPE;
        }
        return PredefinedGenericTypes.ANY_TYPE;
    }

    private IGenericType getDeclaredType(io.nop.xlang.ast.NamedTypeNode typeNode) {
        if (typeNode == null) {
            return null;
        }
        return typeNode.getTypeInfo();
    }

    private IGenericType inferFunctionType(FunctionExpression node, TypeInferenceState outerContext) {
        TypeInferenceState fnState = outerContext.newChild();
        List<IGenericType> argTypes = new ArrayList<>();
        List<String> argNames = new ArrayList<>();

        if (node.getParams() != null) {
            for (ParameterDeclaration param : node.getParams()) {
                IGenericType paramType = getDeclaredType(param.getType());
                if (paramType == null) {
                    paramType = PredefinedGenericTypes.ANY_TYPE;
                }
                if (param.getName() instanceof Identifier) {
                    Identifier id = (Identifier) param.getName();
                    fnState.setVariableType(id.getName(), paramType);
                    id.setReturnTypeInfo(paramType);
                    argNames.add(id.getName());
                } else {
                    argNames.add("arg" + argNames.size());
                }
                argTypes.add(paramType);
            }
        }

        // 登记 arity 区间（required/total），使调用侧 arity 校验计入 default params（roadmap T5-c）。
        // 在处理函数体之前注册，保证函数体内的递归调用也能命中。
        if (node instanceof FunctionDeclaration && ((FunctionDeclaration) node).getName() instanceof Identifier) {
            Identifier nameId = (Identifier) ((FunctionDeclaration) node).getName();
            if (nameId != null && node.getParams() != null) {
                // required 语义对齐运行时 FunctionDeclaration.getDemandArgCount()：从末尾扫描
                List<ParameterDeclaration> params = node.getParams();
                int required = 0;
                for (int i = params.size() - 1; i >= 0; i--) {
                    if (params.get(i).getInitializer() == null) {
                        required = i + 1;
                        break;
                    }
                }
                functionArity.put(nameId.getName(), new int[] { required, params.size() });
            }
        }

        IGenericType declaredReturnType = null;
        if (node instanceof FunctionDeclaration) {
            declaredReturnType = getDeclaredType(((FunctionDeclaration) node).getReturnType());
        } else if (node instanceof ArrowFunctionExpression) {
            declaredReturnType = getDeclaredType(((ArrowFunctionExpression) node).getReturnType());
        }

        fnState.setCurrentReturnType(declaredReturnType);
        ReturnTypeInfo bodyInfo = processAST(node.getBody(), fnState);

        IGenericType returnType = declaredReturnType;
        if (returnType == null) {
            returnType = inferFunctionBodyReturnType(node, bodyInfo);
        }
        if (returnType == null) {
            returnType = PredefinedGenericTypes.ANY_TYPE;
        }

        return new GenericFunctionTypeImpl(argNames, argTypes, returnType);
    }

    private IGenericType inferFunctionBodyReturnType(FunctionExpression node, ReturnTypeInfo bodyInfo) {
        if (node instanceof ArrowFunctionExpression && ((ArrowFunctionExpression) node).isExpression()) {
            return node.getBody() != null && node.getBody().getReturnTypeInfo() != null
                    ? node.getBody().getReturnTypeInfo()
                    : bodyInfo != null ? bodyInfo.getReturnType() : null;
        }
        if (bodyInfo != null && bodyInfo.getReturnType() != null) {
            return bodyInfo.getReturnType();
        }
        return PredefinedGenericTypes.VOID_TYPE;
    }

    private void bindPatternType(XLangASTNode pattern, IGenericType type, TypeInferenceState context) {
        if (pattern == null || context == null) {
            return;
        }

        switch (pattern.getASTKind()) {
            case Identifier:
                Identifier id = (Identifier) pattern;
                IGenericType resolvedType = type != null ? type : PredefinedGenericTypes.ANY_TYPE;
                context.setVariableType(id.getName(), resolvedType);
                id.setReturnTypeInfo(resolvedType);
                break;
            case ArrayBinding:
                bindArrayPattern((ArrayBinding) pattern, type, context);
                break;
            case ObjectBinding:
                bindObjectPattern((ObjectBinding) pattern, type, context);
                break;
            default:
                break;
        }
    }

    private void bindArrayPattern(ArrayBinding pattern, IGenericType type, TypeInferenceState context) {
        IGenericType elementType = getSpreadElementType(type);
        if (pattern.getElements() != null) {
            for (ArrayElementBinding element : pattern.getElements()) {
                bindPatternType(element.getIdentifier(), elementType, context);
                if (element.getInitializer() != null) {
                    processAST(element.getInitializer(), context);
                }
            }
        }
        if (pattern.getRestBinding() != null) {
            bindPatternType(pattern.getRestBinding().getIdentifier(), GenericTypeHelper.buildListType(elementType), context);
        }
    }

    private void bindObjectPattern(ObjectBinding pattern, IGenericType type, TypeInferenceState context) {
        IGenericType valueType = getMapSpreadValueType(type);
        if (pattern.getProperties() != null) {
            for (PropertyBinding prop : pattern.getProperties()) {
                bindPatternType(prop.getIdentifier(), valueType, context);
                if (prop.getInitializer() != null) {
                    processAST(prop.getInitializer(), context);
                }
            }
        }
        if (pattern.getRestBinding() != null) {
            bindPatternType(pattern.getRestBinding().getIdentifier(), GenericTypeHelper.buildMapType(valueType), context);
        }
    }

    private void bindLoopVariable(Expression left, IGenericType itemType, TypeInferenceState context) {
        if (left == null || context == null) {
            return;
        }

        if (left instanceof Identifier) {
            Identifier id = (Identifier) left;
            context.setVariableType(id.getName(), itemType);
            id.setReturnTypeInfo(itemType);
            return;
        }

        processAST(left, context);
    }

    private IGenericType ensureBindingIdentifierType(Identifier id, TypeInferenceState context) {
        IGenericType type = PredefinedGenericTypes.ANY_TYPE;
        if (id == null || context == null) {
            return type;
        }

        IGenericType existingType = context.getVariableType(id.getName());
        if (existingType != null) {
            type = existingType;
        }
        context.setVariableType(id.getName(), type);
        id.setReturnTypeInfo(type);
        return type;
    }

    private IGenericType resolveBindingType(Identifier id, ReturnTypeInfo initInfo, TypeInferenceState context) {
        IGenericType initType = initInfo != null ? initInfo.getReturnType() : null;
        IGenericType existingType = null;
        if (id != null && context != null) {
            existingType = context.getVariableType(id.getName());
        }

        IGenericType resolvedType;
        if (existingType == null || existingType.isAnyType()) {
            resolvedType = initType != null ? initType : PredefinedGenericTypes.ANY_TYPE;
        } else if (initType == null || initType.isAnyType()) {
            resolvedType = existingType;
        } else {
            resolvedType = mergeTypes(existingType, initType);
        }

        if (id != null && context != null) {
            context.setVariableType(id.getName(), resolvedType);
            id.setReturnTypeInfo(resolvedType);
        }
        return resolvedType;
    }

    private IGenericType ensureImportedLocalType(Identifier id, TypeInferenceState context) {
        if (id == null || context == null) {
            return PredefinedGenericTypes.ANY_TYPE;
        }

        IGenericType type = context.getVariableType(id.getName());
        if (type == null) {
            type = PredefinedGenericTypes.ANY_TYPE;
            context.setVariableType(id.getName(), type);
        }
        id.setReturnTypeInfo(type);
        return type;
    }

}
