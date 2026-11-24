/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.xlang.compile;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.commons.text.regex.IRegex;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.xml.XNode;
import io.nop.core.type.IGenericType;
import io.nop.core.type.IFunctionType;
import io.nop.core.type.IUnionType;
import io.nop.core.type.PredefinedGenericTypes;
import io.nop.core.type.utils.GenericTypeHelper;
import io.nop.core.unittest.BaseTestCase;
import io.nop.xlang.ast.*;
import io.nop.xlang.api.XLang;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.nop.xlang.XLangConfigs.CFG_XLANG_TYPE_INFERENCE_ENABLED;
import static io.nop.xlang.XLangErrors.ERR_TYPE_INFER_INCOMPATIBLE_TYPES;
import static org.junit.jupiter.api.Assertions.*;

public class TestTypeInferenceProcessor extends BaseTestCase {

    @BeforeAll
    public static void beforeAll() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void afterAll() {
        CoreInitialization.destroy();
    }

    @Test
    public void testLiteralTypeInference() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        Literal stringLiteral = new Literal();
        stringLiteral.setValue("hello");
        
        ReturnTypeInfo result = processor.processLiteral(stringLiteral, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
        assertEquals(PredefinedGenericTypes.STRING_TYPE, stringLiteral.getReturnTypeInfo());

        Literal intLiteral = new Literal();
        intLiteral.setValue(123);
        
        result = processor.processLiteral(intLiteral, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());

        Literal boolLiteral = new Literal();
        boolLiteral.setValue(true);
        
        result = processor.processLiteral(boolLiteral, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());

        Literal nullLiteral = new Literal();
        nullLiteral.setValue(null);
        
        result = processor.processLiteral(nullLiteral, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.NULL_TYPE, result.getReturnType());
    }

    @Test
    public void testBinaryExpressionTypeInference() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        // 1 + 2 should be int
        BinaryExpression addExpr = new BinaryExpression();
        Literal left = new Literal();
        left.setValue(1);
        Literal right = new Literal();
        right.setValue(2);
        addExpr.setLeft(left);
        addExpr.setRight(right);
        addExpr.setOperator(XLangOperator.ADD);

        ReturnTypeInfo result = processor.processBinaryExpression(addExpr, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());

        // "a" + 1 should be string
        BinaryExpression concatExpr = new BinaryExpression();
        Literal strLeft = new Literal();
        strLeft.setValue("a");
        Literal intRight = new Literal();
        intRight.setValue(1);
        concatExpr.setLeft(strLeft);
        concatExpr.setRight(intRight);
        concatExpr.setOperator(XLangOperator.ADD);

        result = processor.processBinaryExpression(concatExpr, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());

        // 1 < 2 should be boolean
        BinaryExpression compareExpr = new BinaryExpression();
        Literal cmpLeft = new Literal();
        cmpLeft.setValue(1);
        Literal cmpRight = new Literal();
        cmpRight.setValue(2);
        compareExpr.setLeft(cmpLeft);
        compareExpr.setRight(cmpRight);
        compareExpr.setOperator(XLangOperator.LT);

        result = processor.processBinaryExpression(compareExpr, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testIdentifierTypeInference() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        state.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        Identifier id = new Identifier();
        id.setName("x");

        ReturnTypeInfo result = processor.processIdentifier(id, state);
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
        assertEquals(PredefinedGenericTypes.STRING_TYPE, id.getReturnTypeInfo());
    }

    @Test
    public void testVariableDeclaratorInference() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        VariableDeclarator decl = new VariableDeclarator();
        Identifier id = new Identifier();
        id.setName("x");
        decl.setId(id);
        
        Literal init = new Literal();
        init.setValue("hello");
        decl.setInit(init);

        processor.processVariableDeclarator(decl, state);
        
        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("x"));
    }

    @Test
    public void testTypeInferenceStateScope() {
        TypeInferenceState parent = new TypeInferenceState();
        parent.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        TypeInferenceState child = parent.newChild();
        assertNotNull(child);
        
        assertEquals(PredefinedGenericTypes.STRING_TYPE, child.getVariableType("x"));
        
        child.setVariableType("y", PredefinedGenericTypes.INT_TYPE);
        assertEquals(PredefinedGenericTypes.INT_TYPE, child.getVariableType("y"));
        assertNull(parent.getVariableType("y"));

        child.setNarrowedType("x", PredefinedGenericTypes.ANY_TYPE);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, child.getVariableType("x"));
    }

    @Test
    public void testUnionTypeNarrowingFromCondition() {
        // x: string|null, 条件 x != null → true 分支窄化为 string（强断言版本）
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.STRING_TYPE,
                PredefinedGenericTypes.NULL_TYPE));

        BinaryExpression condition = new BinaryExpression();
        condition.setOperator(XLangOperator.NE);
        condition.setLeft(Identifier.valueOf(null, "x"));
        Literal nullLit = new Literal();
        nullLit.setValue(null);
        condition.setRight(nullLit);

        Map<String, IGenericType> narrowedTypes = UnionTypeNarrower.collectNarrowedTypes(condition, true, state);

        assertEquals(1, narrowedTypes.size());
        assertEquals(PredefinedGenericTypes.STRING_TYPE, narrowedTypes.get("x"));
    }

    @Test
    public void testMemberExpressionOnList() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        
        state.setVariableType("list", PredefinedGenericTypes.LIST_ANY_TYPE);

        MemberExpression member = new MemberExpression();
        Identifier list = new Identifier();
        list.setName("list");
        member.setObject(list);
        
        Identifier prop = new Identifier();
        prop.setName("length");
        member.setProperty(prop);

        ReturnTypeInfo result = processor.processMemberExpression(member, state);
        
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testMemberExpressionOnMap() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        
        state.setVariableType("map", PredefinedGenericTypes.MAP_TYPE);

        MemberExpression member = new MemberExpression();
        Identifier map = new Identifier();
        map.setName("map");
        member.setObject(map);
        
        Identifier prop = new Identifier();
        prop.setName("size");
        member.setProperty(prop);

        ReturnTypeInfo result = processor.processMemberExpression(member, state);
        
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testMemberExpressionOnString() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        
        state.setVariableType("str", PredefinedGenericTypes.STRING_TYPE);

        MemberExpression member = new MemberExpression();
        Identifier str = new Identifier();
        str.setName("str");
        member.setObject(str);
        
        Identifier prop = new Identifier();
        prop.setName("length");
        member.setProperty(prop);

        ReturnTypeInfo result = processor.processMemberExpression(member, state);
        
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testNumericTypePromotion() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        BinaryExpression expr = new BinaryExpression();
        expr.setOperator(XLangOperator.ADD);
        
        Literal left = new Literal();
        left.setValue(1L);
        expr.setLeft(left);
        
        Literal right = new Literal();
        right.setValue(2);
        expr.setRight(right);

        ReturnTypeInfo result = processor.processBinaryExpression(expr, state);
        
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.LONG_TYPE, result.getReturnType());
    }

    @Test
    public void testNumericTypePromotionDouble() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        BinaryExpression expr = new BinaryExpression();
        expr.setOperator(XLangOperator.ADD);
        
        Literal left = new Literal();
        left.setValue(1.0);
        expr.setLeft(left);
        
        Literal right = new Literal();
        right.setValue(2);
        expr.setRight(right);

        ReturnTypeInfo result = processor.processBinaryExpression(expr, state);
        
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.DOUBLE_TYPE, result.getReturnType());
    }

    @Test
    public void testComparisonOperators() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        XLangOperator[] compareOps = {XLangOperator.LT, XLangOperator.LE, XLangOperator.GT, XLangOperator.GE};
        
        for (XLangOperator op : compareOps) {
            BinaryExpression expr = new BinaryExpression();
            expr.setOperator(op);
            
            Literal left = new Literal();
            left.setValue(1);
            expr.setLeft(left);
            
            Literal right = new Literal();
            right.setValue(2);
            expr.setRight(right);

            ReturnTypeInfo result = processor.processBinaryExpression(expr, state);
            
            assertNotNull(result);
            assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
        }
    }

    @Test
    public void testArithmeticOperators() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        XLangOperator[] arithOps = {XLangOperator.MINUS, XLangOperator.MULTIPLY, XLangOperator.DIVIDE, XLangOperator.MOD};
        
        for (XLangOperator op : arithOps) {
            BinaryExpression expr = new BinaryExpression();
            expr.setOperator(op);
            
            Literal left = new Literal();
            left.setValue(10);
            expr.setLeft(left);
            
            Literal right = new Literal();
            right.setValue(2);
            expr.setRight(right);

            ReturnTypeInfo result = processor.processBinaryExpression(expr, state);
            
            assertNotNull(result);
            assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
        }
    }

    @Test
    public void testLogicalExpressionType() {
        // x: string|null, 条件 x != null && true → AND true 分支窄化 x 为 string（强断言版本）
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.STRING_TYPE,
                PredefinedGenericTypes.NULL_TYPE));

        BinaryExpression neNull = new BinaryExpression();
        neNull.setOperator(XLangOperator.NE);
        neNull.setLeft(Identifier.valueOf(null, "x"));
        Literal nullLit = new Literal();
        nullLit.setValue(null);
        neNull.setRight(nullLit);

        LogicalExpression expr = new LogicalExpression();
        expr.setOperator(XLangOperator.AND);
        expr.setLeft(neNull);
        expr.setRight(literal(true));

        Map<String, IGenericType> narrowed = UnionTypeNarrower.collectNarrowedTypes(expr, true, state);

        assertEquals(1, narrowed.size());
        assertEquals(PredefinedGenericTypes.STRING_TYPE, narrowed.get("x"));
    }

    @Test
    public void testVariableDeclaratorWithExplicitType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        VariableDeclarator decl = new VariableDeclarator();
        Identifier id = new Identifier();
        id.setName("x");
        decl.setId(id);
        
        TypeNameNode typeNode = TypeNameNode.fromTypeInfo(
                SourceLocation.fromClass(TestTypeInferenceProcessor.class),
                PredefinedGenericTypes.STRING_TYPE);
        decl.setVarType(typeNode);
        
        Literal init = new Literal();
        init.setValue(123);
        decl.setInit(init);

        processor.processVariableDeclarator(decl, state);
        
        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("x"));
    }

    @Test
    public void testUnionReturnType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        
        ReturnTypeInfo r1 = new ReturnTypeInfo();
        r1.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        
        ReturnTypeInfo r2 = new ReturnTypeInfo();
        r2.setReturnType(PredefinedGenericTypes.INT_TYPE);

        ReturnTypeInfo union = processor.union(r1, r2);
        assertNotNull(union);
        assertNotNull(union.getReturnType());
        assertTrue(union.getReturnType() instanceof IUnionType);
        assertFalse(union.isOtherBranchNoReturn());
    }

    @Test
    public void testUnionSameType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        
        ReturnTypeInfo r1 = new ReturnTypeInfo();
        r1.setReturnType(PredefinedGenericTypes.STRING_TYPE);
        
        ReturnTypeInfo r2 = new ReturnTypeInfo();
        r2.setReturnType(PredefinedGenericTypes.STRING_TYPE);

        ReturnTypeInfo union = processor.union(r1, r2);
        assertNotNull(union);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, union.getReturnType());
        assertFalse(union.getReturnType() instanceof IUnionType);
    }

    @Test
    public void testUnionWithNull() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        
        ReturnTypeInfo r1 = new ReturnTypeInfo();
        r1.setReturnType(PredefinedGenericTypes.STRING_TYPE);

        ReturnTypeInfo result = processor.union(r1, null);
        
        assertNotNull(result);
        assertTrue(result.isOtherBranchNoReturn());
    }

    @Test
    public void testTypeErrorCollector() {
        TypeErrorCollector collector = new TypeErrorCollector();
        
        assertFalse(collector.hasErrors());
        assertEquals(0, collector.getErrors().size());
        
        collector.error(null, new NopException(ERR_TYPE_INFER_INCOMPATIBLE_TYPES).param("type", "test error"));
        
        assertTrue(collector.hasErrors());
        assertEquals(1, collector.getErrors().size());
    }

    @Test
    public void testCallExpressionWithNoCallee() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        CallExpression call = new CallExpression();
        Identifier callee = new Identifier();
        callee.setName("unknownFunc");
        call.setCallee(callee);
        call.setArguments(java.util.Collections.emptyList());

        ReturnTypeInfo result = processor.processCallExpression(call, state);
        
        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testProgramTracksSequentialAssignments() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        VariableDeclarator decl = new VariableDeclarator();
        decl.setId(Identifier.valueOf(null, "x"));
        Literal init = new Literal();
        init.setValue("s");
        decl.setInit(init);

        VariableDeclaration varDecl = new VariableDeclaration();
        varDecl.setDeclarators(java.util.Collections.singletonList(decl));

        AssignmentExpression assign = AssignmentExpression.valueOf(null,
                Identifier.valueOf(null, "x"), XLangOperator.ASSIGN, literal(1));

        Program program = new Program();
        program.setBody(java.util.Arrays.asList(varDecl, assign));

        processor.processProgram(program, state);

        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("x"));
    }

    @Test
    public void testReturnStatementChecksExpectedType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.STRING_TYPE);

        ReturnStatement stmt = ReturnStatement.valueOf(null, literal(123));
        ReturnTypeInfo result = processor.processReturnStatement(stmt, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
        assertTrue(processor.getErrors().hasErrors());
        assertEquals(1, processor.getErrors().getErrors().size());
    }

    @Test
    public void testIfStatementMergesAssignedVariableTypes() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        AssignmentExpression assignInt = AssignmentExpression.valueOf(null,
                Identifier.valueOf(null, "x"), XLangOperator.ASSIGN, literal(1));
        AssignmentExpression assignLong = AssignmentExpression.valueOf(null,
                Identifier.valueOf(null, "x"), XLangOperator.ASSIGN, literal(2L));

        IfStatement stmt = new IfStatement();
        stmt.setTest(literal(true));
        stmt.setConsequent(assignInt);
        stmt.setAlternate(assignLong);

        processor.processIfStatement(stmt, state);

        IGenericType type = state.getVariableType("x");
        assertTrue(type instanceof IUnionType);
        assertUnionContains(type, PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.LONG_TYPE);
    }

    @Test
    public void testIfStatementWithoutElseKeepsOriginalType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        IfStatement stmt = new IfStatement();
        stmt.setTest(literal(true));
        stmt.setConsequent(AssignmentExpression.valueOf(null,
                Identifier.valueOf(null, "x"), XLangOperator.ASSIGN, literal(1)));

        processor.processIfStatement(stmt, state);

        IGenericType type = state.getVariableType("x");
        assertTrue(type instanceof IUnionType);
        assertUnionContains(type, PredefinedGenericTypes.STRING_TYPE, PredefinedGenericTypes.INT_TYPE);
    }

    @Test
    public void testArrayExpressionInfersUnionElementType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        ReturnTypeInfo result = processor.processArrayExpression(ArrayExpression.valueOf(null,
                java.util.Arrays.asList(literal(1), literal("x"))), new TypeInferenceState());

        assertNotNull(result);
        assertTrue(result.getReturnType().isListLike());
        assertUnionContains(result.getReturnType().getComponentType(),
                PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.STRING_TYPE);
    }

    @Test
    public void testObjectExpressionInfersMapValueType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        PropertyAssignment p1 = new PropertyAssignment();
        p1.setKey(literal("a"));
        p1.setValue(literal(1));

        PropertyAssignment p2 = new PropertyAssignment();
        p2.setKey(literal("b"));
        p2.setValue(literal("x"));

        ReturnTypeInfo result = processor.processObjectExpression(ObjectExpression.valueOf(null,
                java.util.Arrays.asList(p1, p2)), new TypeInferenceState());

        assertNotNull(result);
        assertTrue(result.getReturnType().isMapLike());
        assertUnionContains(result.getReturnType().getMapValueType(),
                PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.STRING_TYPE);
    }

    @Test
    public void testCompoundAssignmentKeepsStringConcatenationType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        AssignmentExpression expr = AssignmentExpression.valueOf(null,
                Identifier.valueOf(null, "x"), XLangOperator.SELF_ASSIGN_ADD, literal(1));

        ReturnTypeInfo result = processor.processAssignmentExpression(expr, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("x"));
    }

    @Test
    public void testVariableDeclarationSupportsMultipleDeclarators() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        VariableDeclaration declaration = new VariableDeclaration();
        declaration.setDeclarators(java.util.Arrays.asList(
                VariableDeclarator.valueOf(null, Identifier.valueOf(null, "a"), null, literal(1)),
                VariableDeclarator.valueOf(null, Identifier.valueOf(null, "b"), null, literal("x"))));

        processor.processVariableDeclaration(declaration, state);

        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("a"));
        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("b"));
    }

    @Test
    public void testArrayBindingUsesInitializerElementType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        ArrayElementBinding e1 = new ArrayElementBinding();
        e1.setIdentifier(Identifier.valueOf(null, "a"));
        ArrayElementBinding e2 = new ArrayElementBinding();
        e2.setIdentifier(Identifier.valueOf(null, "b"));

        ArrayBinding binding = new ArrayBinding();
        binding.setElements(java.util.Arrays.asList(e1, e2));

        VariableDeclarator declarator = VariableDeclarator.valueOf(null, binding, null,
                ArrayExpression.valueOf(null, java.util.Arrays.asList(literal(1), literal(2))));

        processor.processVariableDeclarator(declarator, state);

        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("a"));
        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("b"));
    }

    @Test
    public void testObjectBindingUsesInitializerValueType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        PropertyBinding prop = new PropertyBinding();
        prop.setPropName("name");
        prop.setIdentifier(Identifier.valueOf(null, "name"));

        ObjectBinding binding = new ObjectBinding();
        binding.setProperties(java.util.Collections.singletonList(prop));

        VariableDeclarator declarator = VariableDeclarator.valueOf(null, binding, null,
                objectExpressionWithSingleProperty("name", literal("x")));

        processor.processVariableDeclarator(declarator, state);

        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("name"));
    }

    @Test
    public void testFunctionDeclarationInfersFunctionTypeFromReturn() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        ParameterDeclaration param = XLangASTBuilder.paramDecl(null, "a", PredefinedGenericTypes.STRING_TYPE);
        BlockStatement body = new BlockStatement();
        body.setBody(java.util.Collections.singletonList(
                ReturnStatement.valueOf(null, Identifier.valueOf(null, "a"))));

        FunctionDeclaration fn = new FunctionDeclaration();
        fn.setName(Identifier.valueOf(null, "echo"));
        fn.setParams(java.util.Collections.singletonList(param));
        fn.setBody(body);

        ReturnTypeInfo result = processor.processFunctionDeclaration(fn, state);

        assertNotNull(result);
        assertTrue(result.getReturnType().isFunction());
        IFunctionType fnType = (IFunctionType) result.getReturnType();
        assertEquals(PredefinedGenericTypes.STRING_TYPE, fnType.getFuncArgTypes().get(0));
        assertEquals(PredefinedGenericTypes.STRING_TYPE, fnType.getFuncReturnType());
        assertEquals(result.getReturnType(), state.getVariableType("echo"));
    }

    @Test
    public void testArrowFunctionExpressionInfersExpressionBodyType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ArrowFunctionExpression fn = new ArrowFunctionExpression();
        fn.setParams(java.util.Collections.singletonList(
                XLangASTBuilder.paramDecl(null, "x", PredefinedGenericTypes.INT_TYPE)));

        BinaryExpression body = new BinaryExpression();
        body.setLeft(Identifier.valueOf(null, "x"));
        body.setRight(literal(1));
        body.setOperator(XLangOperator.ADD);
        fn.setBody(body);

        ReturnTypeInfo result = processor.processArrowFunctionExpression(fn, new TypeInferenceState());

        assertNotNull(result);
        assertTrue(result.getReturnType().isFunction());
        IFunctionType fnType = (IFunctionType) result.getReturnType();
        assertEquals(PredefinedGenericTypes.INT_TYPE, fnType.getFuncArgTypes().get(0));
        assertEquals(PredefinedGenericTypes.INT_TYPE, fnType.getFuncReturnType());
    }

    @Test
    public void testCallExpressionAppliesGenericTypeArgumentsToReturnType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        IGenericType identityType = new io.nop.core.type.impl.GenericFunctionTypeImpl(
                java.util.Collections.singletonList(PredefinedGenericTypes.VARIABLE_T_TYPE),
                java.util.Collections.singletonList("value"),
                java.util.Collections.singletonList(PredefinedGenericTypes.VARIABLE_T_TYPE),
                PredefinedGenericTypes.VARIABLE_T_TYPE);
        state.setVariableType("identity", identityType);

        CallExpression call = new CallExpression();
        call.setCallee(Identifier.valueOf(null, "identity"));
        call.setArguments(java.util.Collections.singletonList(literal("x")));

        ReturnTypeInfo result = processor.processCallExpression(call, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testMemberExpressionReturnsParameterizedListComponentType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("numbers", GenericTypeHelper.buildListType(PredefinedGenericTypes.INT_TYPE));

        MemberExpression member = new MemberExpression();
        member.setObject(Identifier.valueOf(null, "numbers"));
        member.setProperty(Identifier.valueOf(null, "first"));

        ReturnTypeInfo result = processor.processMemberExpression(member, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testUnaryNotReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        UnaryExpression expr = new UnaryExpression();
        expr.setOperator(XLangOperator.NOT);
        expr.setArgument(literal("x"));

        ReturnTypeInfo result = processor.processUnaryExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testUnaryMinusPreservesNumericType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        UnaryExpression expr = new UnaryExpression();
        expr.setOperator(XLangOperator.MINUS);
        expr.setArgument(literal(1L));

        ReturnTypeInfo result = processor.processUnaryExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.LONG_TYPE, result.getReturnType());
    }

    @Test
    public void testUpdateExpressionWritesBackNumericType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.INT_TYPE);

        UpdateExpression expr = new UpdateExpression();
        expr.setOperator(XLangOperator.SELF_INC);
        expr.setArgument(Identifier.valueOf(null, "x"));

        ReturnTypeInfo result = processor.processUpdateExpression(expr, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("x"));
    }

    @Test
    public void testTypeOfExpressionReturnsString() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        TypeOfExpression expr = new TypeOfExpression();
        expr.setArgument(literal(1));

        ReturnTypeInfo result = processor.processTypeOfExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testInstanceOfExpressionReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        InstanceOfExpression expr = new InstanceOfExpression();
        expr.setValue(Identifier.valueOf(null, "x"));
        expr.setRefType(XLangTypeHelper.buildTypeNode(PredefinedGenericTypes.STRING_TYPE));

        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.ANY_TYPE);

        ReturnTypeInfo result = processor.processInstanceOfExpression(expr, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testCastExpressionUsesDeclaredType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CastExpression expr = new CastExpression();
        expr.setValue(literal(1));
        expr.setAsType(XLangTypeHelper.buildTypeNode(PredefinedGenericTypes.STRING_TYPE));

        ReturnTypeInfo result = processor.processCastExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testSequenceExpressionReturnsLastType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        SequenceExpression expr = new SequenceExpression();
        expr.setExpressions(java.util.Arrays.asList(literal(1), literal("x")));

        ReturnTypeInfo result = processor.processSequenceExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testTemplateStringLiteralReturnsString() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        TemplateStringLiteral literal = new TemplateStringLiteral();
        literal.setValue("hello ${name}");

        ReturnTypeInfo result = processor.processTemplateStringLiteral(literal, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testAwaitExpressionPropagatesArgumentType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("promise", PredefinedGenericTypes.STRING_TYPE);

        AwaitExpression expr = new AwaitExpression();
        expr.setArgument(Identifier.valueOf(null, "promise"));

        ReturnTypeInfo result = processor.processAwaitExpression(expr, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testNewExpressionUsesDeclaredCalleeType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        NewExpression expr = new NewExpression();
        expr.setCallee(XLangTypeHelper.buildTypeNode(PredefinedGenericTypes.STRING_TYPE));
        expr.setArguments(java.util.Collections.singletonList(literal(1)));

        ReturnTypeInfo result = processor.processNewExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testForOfBindsLoopVariableToElementType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("items", GenericTypeHelper.buildListType(PredefinedGenericTypes.INT_TYPE));

        Identifier item = Identifier.valueOf(null, "item");

        ForOfStatement stmt = new ForOfStatement();
        stmt.setLeft(item);
        stmt.setRight(Identifier.valueOf(null, "items"));
        stmt.setBody(Identifier.valueOf(null, "item"));

        processor.processForOfStatement(stmt, state);

        assertEquals(PredefinedGenericTypes.INT_TYPE, item.getReturnTypeInfo());
    }

    @Test
    public void testForInBindsLoopVariableToString() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("map", GenericTypeHelper.buildMapType(PredefinedGenericTypes.INT_TYPE));

        Identifier key = Identifier.valueOf(null, "key");

        ForInStatement stmt = new ForInStatement();
        stmt.setLeft(key);
        stmt.setRight(Identifier.valueOf(null, "map"));
        stmt.setBody(Identifier.valueOf(null, "key"));

        processor.processForInStatement(stmt, state);

        assertEquals(PredefinedGenericTypes.STRING_TYPE, key.getReturnTypeInfo());
    }

    @Test
    public void testConcatExpressionReturnsString() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ConcatExpression expr = new ConcatExpression();
        expr.setExpressions(java.util.Arrays.asList(literal(1), literal("x")));

        ReturnTypeInfo result = processor.processConcatExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testBraceExpressionPropagatesInnerType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        BraceExpression expr = new BraceExpression();
        expr.setExpr(literal(1L));

        ReturnTypeInfo result = processor.processBraceExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.LONG_TYPE, result.getReturnType());
    }

    @Test
    public void testChainExpressionPropagatesInnerType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        ChainExpression expr = ChainExpression.valueOf(null, Identifier.valueOf(null, "x"), true);

        ReturnTypeInfo result = processor.processChainExpression(expr, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testInExpressionReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        InExpression expr = new InExpression();
        expr.setLeft(literal("name"));
        expr.setRight(objectExpressionWithSingleProperty("name", literal(1)));

        ReturnTypeInfo result = processor.processInExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testWhileStatementReturnsBodyType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.INT_TYPE);

        WhileStatement stmt = new WhileStatement();
        stmt.setTest(literal(true));
        stmt.setBody(Identifier.valueOf(null, "x"));

        ReturnTypeInfo result = processor.processWhileStatement(stmt, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testForStatementBodySeesInitVariable() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        VariableDeclarator decl = new VariableDeclarator();
        decl.setId(Identifier.valueOf(null, "i"));
        decl.setInit(literal(0));

        VariableDeclaration init = new VariableDeclaration();
        init.setDeclarators(java.util.Collections.singletonList(decl));

        ForStatement stmt = new ForStatement();
        stmt.setInit(init);
        stmt.setTest(literal(true));
        stmt.setUpdate(Identifier.valueOf(null, "i"));
        stmt.setBody(Identifier.valueOf(null, "i"));

        ReturnTypeInfo result = processor.processForStatement(stmt, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testRegExpLiteralReturnsRegexType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        RegExpLiteral expr = new RegExpLiteral();
        expr.setPattern("a+");

        ReturnTypeInfo result = processor.processRegExpLiteral(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(IRegex.class.getName(), result.getReturnType().getTypeName());
    }

    @Test
    public void testDeleteStatementReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.STRING_TYPE);

        DeleteStatement stmt = new DeleteStatement();
        stmt.setArgument(Identifier.valueOf(null, "x"));

        ReturnTypeInfo result = processor.processDeleteStatement(stmt, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testCompareOpExpressionReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CompareOpExpression expr = new CompareOpExpression();
        expr.setOp("eq");
        expr.setLeft(literal(1));
        expr.setRight(literal(1));

        ReturnTypeInfo result = processor.processCompareOpExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testAssertOpExpressionReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        AssertOpExpression expr = new AssertOpExpression();
        expr.setOp("not-empty");
        expr.setValue(literal("x"));

        ReturnTypeInfo result = processor.processAssertOpExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testBetweenOpExpressionReturnsBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        BetweenOpExpression expr = new BetweenOpExpression();
        expr.setOp("between");
        expr.setValue(literal(2));
        expr.setMin(literal(1));
        expr.setMax(literal(3));

        ReturnTypeInfo result = processor.processBetweenOpExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, result.getReturnType());
    }

    @Test
    public void testCatchClauseBindsExceptionVariable() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CatchClause clause = new CatchClause();
        clause.setName(Identifier.valueOf(null, "ex"));
        clause.setVarType(XLangTypeHelper.buildTypeNode(PredefinedGenericTypes.STRING_TYPE));
        clause.setBody(Identifier.valueOf(null, "ex"));

        ReturnTypeInfo result = processor.processCatchClause(clause, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testTryStatementMergesBlockCatchAndFinalizerResults() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CatchClause clause = new CatchClause();
        clause.setName(Identifier.valueOf(null, "ex"));
        clause.setBody(literal("catch"));

        TryStatement stmt = new TryStatement();
        stmt.setBlock(literal(1));
        stmt.setCatchHandler(clause);
        stmt.setFinalizer(literal(true));

        ReturnTypeInfo result = processor.processTryStatement(stmt, new TypeInferenceState());

        assertNotNull(result);
        assertTrue(result.getReturnType() instanceof IUnionType);
        assertUnionContains(result.getReturnType(),
                PredefinedGenericTypes.INT_TYPE,
                PredefinedGenericTypes.STRING_TYPE,
                PredefinedGenericTypes.BOOLEAN_TYPE);
    }

    @Test
    public void testSwitchCaseReturnsConsequentType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        SwitchCase switchCase = new SwitchCase();
        switchCase.setTest(literal(1));
        switchCase.setConsequent(
                java.util.Collections.singletonList(ExpressionStatement.valueOf(null, literal("x"))));

        ReturnTypeInfo result = processor.processSwitchCase(switchCase, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testSpreadElementPropagatesArgumentType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("items", GenericTypeHelper.buildListType(PredefinedGenericTypes.INT_TYPE));

        SpreadElement spread = new SpreadElement();
        spread.setArgument(Identifier.valueOf(null, "items"));

        ReturnTypeInfo result = processor.processSpreadElement(spread, state);

        assertNotNull(result);
        assertEquals(GenericTypeHelper.buildListType(PredefinedGenericTypes.INT_TYPE), result.getReturnType());
    }

    @Test
    public void testUsingStatementReturnsBodyType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        VariableDeclarator decl = new VariableDeclarator();
        decl.setId(Identifier.valueOf(null, "x"));
        decl.setInit(literal("hello"));

        VariableDeclaration vars = new VariableDeclaration();
        vars.setDeclarators(java.util.Collections.singletonList(decl));

        UsingStatement stmt = new UsingStatement();
        stmt.setVars(vars);
        stmt.setBody(Identifier.valueOf(null, "x"));

        ReturnTypeInfo result = processor.processUsingStatement(stmt, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testTextOutputExpressionReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        TextOutputExpression expr = new TextOutputExpression();
        expr.setText("hello");

        ReturnTypeInfo result = processor.processTextOutputExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testEscapeOutputExpressionReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        EscapeOutputExpression expr = new EscapeOutputExpression();
        expr.setEscapeMode(XLangEscapeMode.xml);
        expr.setText(literal("hello"));

        ReturnTypeInfo result = processor.processEscapeOutputExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testCollectOutputExpressionReturnsStringForTextMode() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CollectOutputExpression expr = new CollectOutputExpression();
        expr.setOutputMode(XLangOutputMode.text);
        expr.setBody(literal("hello"));

        ReturnTypeInfo result = processor.processCollectOutputExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testCollectOutputExpressionReturnsNodeForNodeMode() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CollectOutputExpression expr = new CollectOutputExpression();
        expr.setOutputMode(XLangOutputMode.node);
        expr.setBody(literal("hello"));

        ReturnTypeInfo result = processor.processCollectOutputExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(XNode.class.getName(), result.getReturnType().getTypeName());
    }

    @Test
    public void testCollectOutputExpressionReturnsSqlForSqlMode() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CollectOutputExpression expr = new CollectOutputExpression();
        expr.setOutputMode(XLangOutputMode.sql);
        expr.setBody(literal("select 1"));

        ReturnTypeInfo result = processor.processCollectOutputExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(SQL.class.getName(), result.getReturnType().getTypeName());
    }

    @Test
    public void testGenNodeAttrExpressionReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        GenNodeAttrExpression expr = new GenNodeAttrExpression();
        expr.setName("id");
        expr.setValue(literal(1));

        ReturnTypeInfo result = processor.processGenNodeAttrExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testGenNodeExpressionReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        GenNodeAttrExpression attr = new GenNodeAttrExpression();
        attr.setName("id");
        attr.setValue(literal(1));

        GenNodeExpression expr = new GenNodeExpression();
        expr.setTagName(literal("div"));
        expr.setAttrs(java.util.Collections.singletonList(attr));
        expr.setBody(literal("hello"));

        ReturnTypeInfo result = processor.processGenNodeExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testEmptyStatementReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ReturnTypeInfo result = processor.processEmptyStatement(new EmptyStatement(), new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testBreakStatementReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ReturnTypeInfo result = processor.processBreakStatement(new BreakStatement(), new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testContinueStatementReturnsVoid() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ReturnTypeInfo result = processor.processContinueStatement(new ContinueStatement(), new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.VOID_TYPE, result.getReturnType());
    }

    @Test
    public void testThrowStatementReturnsArgumentType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ThrowStatement stmt = new ThrowStatement();
        stmt.setArgument(literal("boom"));

        ReturnTypeInfo result = processor.processThrowStatement(stmt, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testThisExpressionReturnsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ReturnTypeInfo result = processor.processThisExpression(new ThisExpression(), new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testSuperExpressionReturnsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ReturnTypeInfo result = processor.processSuperExpression(new SuperExpression(), new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testPropertyBindingUsesInitializerType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        PropertyBinding binding = new PropertyBinding();
        binding.setPropName("name");
        binding.setIdentifier(Identifier.valueOf(null, "name"));
        binding.setInitializer(literal("x"));

        TypeInferenceState state = new TypeInferenceState();
        ReturnTypeInfo result = processor.processPropertyBinding(binding, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("name"));
    }

    @Test
    public void testRestBindingUsesInitializerType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        RestBinding binding = new RestBinding();
        binding.setIdentifier(Identifier.valueOf(null, "rest"));
        binding.setInitializer(objectExpressionWithSingleProperty("k", literal(1)));

        TypeInferenceState state = new TypeInferenceState();
        ReturnTypeInfo result = processor.processRestBinding(binding, state);

        assertNotNull(result);
        assertEquals(state.getVariableType("rest"), result.getReturnType());
    }

    @Test
    public void testArrayElementBindingUsesInitializerType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ArrayElementBinding binding = new ArrayElementBinding();
        binding.setIdentifier(Identifier.valueOf(null, "item"));
        binding.setInitializer(literal(1));

        TypeInferenceState state = new TypeInferenceState();
        ReturnTypeInfo result = processor.processArrayElementBinding(binding, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("item"));
    }

    @Test
    public void testObjectBindingProcessesChildren() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        PropertyBinding property = new PropertyBinding();
        property.setPropName("name");
        property.setIdentifier(Identifier.valueOf(null, "name"));
        property.setInitializer(literal("x"));

        ObjectBinding binding = new ObjectBinding();
        binding.setProperties(java.util.Collections.singletonList(property));

        TypeInferenceState state = new TypeInferenceState();
        ReturnTypeInfo result = processor.processObjectBinding(binding, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("name"));
    }

    @Test
    public void testArrayBindingProcessesChildren() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ArrayElementBinding element = new ArrayElementBinding();
        element.setIdentifier(Identifier.valueOf(null, "item"));
        element.setInitializer(literal(1));

        ArrayBinding binding = new ArrayBinding();
        binding.setElements(java.util.Collections.singletonList(element));

        TypeInferenceState state = new TypeInferenceState();
        ReturnTypeInfo result = processor.processArrayBinding(binding, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("item"));
    }

    @Test
    public void testImportDefaultSpecifierRegistersLocalAsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        ImportDefaultSpecifier spec = new ImportDefaultSpecifier();
        spec.setLocal(Identifier.valueOf(null, "foo"));

        ReturnTypeInfo result = processor.processImportDefaultSpecifier(spec, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
        assertEquals(PredefinedGenericTypes.ANY_TYPE, state.getVariableType("foo"));
    }

    @Test
    public void testImportNamespaceSpecifierRegistersLocalAsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        ImportNamespaceSpecifier spec = new ImportNamespaceSpecifier();
        spec.setLocal(Identifier.valueOf(null, "ns"));

        ReturnTypeInfo result = processor.processImportNamespaceSpecifier(spec, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
        assertEquals(PredefinedGenericTypes.ANY_TYPE, state.getVariableType("ns"));
    }

    // ==================== 回归测试：2026-09-05 类型推导修复 ====================

    @Test
    public void testSwitchStatementProcessesCasesAndDefault() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        SwitchCase case1 = new SwitchCase();
        case1.setTest(literal(1));
        case1.setConsequent(java.util.Collections.singletonList(
                ExpressionStatement.valueOf(null, literal("one"))));

        SwitchStatement stmt = new SwitchStatement();
        stmt.setDiscriminant(literal(1));
        stmt.setCases(java.util.Collections.singletonList(case1));
        stmt.setDefaultCase(java.util.Collections.singletonList(
                ExpressionStatement.valueOf(null, literal(0))));

        ReturnTypeInfo result = processor.processSwitchStatement(stmt, state);

        assertNotNull(result);
        assertUnionContains(result.getReturnType(),
                PredefinedGenericTypes.STRING_TYPE, PredefinedGenericTypes.INT_TYPE);
    }

    @Test
    public void testSwitchCaseReturnContributesToFunctionReturnType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        // switch 的 case 中只有 return 语句应计入函数返回类型
        SwitchCase case1 = new SwitchCase();
        case1.setTest(literal(1));
        case1.setConsequent(java.util.Collections.singletonList(
                ReturnStatement.valueOf(null, literal("s"))));

        SwitchStatement switchStmt = new SwitchStatement();
        switchStmt.setDiscriminant(literal(1));
        switchStmt.setCases(java.util.Collections.singletonList(case1));

        BlockStatement body = new BlockStatement();
        body.setBody(java.util.Arrays.asList(
                ExpressionStatement.valueOf(null, switchStmt)));

        FunctionDeclaration fn = new FunctionDeclaration();
        fn.setName(Identifier.valueOf(null, "f"));
        fn.setParams(java.util.Collections.emptyList());
        fn.setBody(body);

        ReturnTypeInfo result = processor.processFunctionDeclaration(fn, state);

        assertNotNull(result);
        assertTrue(result.getReturnType().isFunction());
        IFunctionType fnType = (IFunctionType) result.getReturnType();
        assertEquals(PredefinedGenericTypes.STRING_TYPE, fnType.getFuncReturnType());
    }

    @Test
    public void testFunctionReturnIgnoresNonReturnStatements() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        // let x = 1; return "s" => 返回类型应为 string，而不是 int|string
        VariableDeclaration varDecl = new VariableDeclaration();
        VariableDeclarator decl = new VariableDeclarator();
        decl.setId(Identifier.valueOf(null, "x"));
        decl.setInit(literal(1));
        varDecl.setDeclarators(java.util.Collections.singletonList(decl));

        BlockStatement body = new BlockStatement();
        body.setBody(java.util.Arrays.asList(varDecl, ReturnStatement.valueOf(null, literal("s"))));

        FunctionDeclaration fn = new FunctionDeclaration();
        fn.setName(Identifier.valueOf(null, "f"));
        fn.setParams(java.util.Collections.emptyList());
        fn.setBody(body);

        ReturnTypeInfo result = processor.processFunctionDeclaration(fn, state);

        assertNotNull(result);
        assertTrue(result.getReturnType().isFunction());
        IFunctionType fnType = (IFunctionType) result.getReturnType();
        assertEquals(PredefinedGenericTypes.STRING_TYPE, fnType.getFuncReturnType());
    }

    @Test
    public void testBlockAssignmentPropagatesToOuterScope() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.INT_TYPE);

        BlockStatement block = new BlockStatement();
        block.setBody(java.util.Collections.singletonList(
                AssignmentExpression.valueOf(null, Identifier.valueOf(null, "x"),
                        XLangOperator.ASSIGN, literal("s"))));

        processor.processBlockStatement(block, state);

        IGenericType type = state.getVariableType("x");
        assertTrue(type instanceof IUnionType);
        assertUnionContains(type, PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.STRING_TYPE);
    }

    @Test
    public void testLoopBodyWidensVariableType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.INT_TYPE);

        WhileStatement stmt = new WhileStatement();
        stmt.setTest(literal(true));
        stmt.setBody(AssignmentExpression.valueOf(null, Identifier.valueOf(null, "x"),
                XLangOperator.ASSIGN, literal("s")));

        processor.processWhileStatement(stmt, state);

        IGenericType type = state.getVariableType("x");
        assertTrue(type instanceof IUnionType);
        assertUnionContains(type, PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.STRING_TYPE);
    }

    @Test
    public void testLogicalAndRightOperandAssignmentPropagates() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("cond", PredefinedGenericTypes.BOOLEAN_TYPE);

        LogicalExpression expr = new LogicalExpression();
        expr.setOperator(XLangOperator.AND);
        expr.setLeft(Identifier.valueOf(null, "cond"));
        expr.setRight(AssignmentExpression.valueOf(null, Identifier.valueOf(null, "b"),
                XLangOperator.ASSIGN, literal(1)));

        processor.processLogicalExpression(expr, state);

        assertEquals(PredefinedGenericTypes.INT_TYPE, state.getVariableType("b"));
    }

    @Test
    public void testInstanceOfFalseBranchNarrowsFromDeclaredType() {
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.STRING_TYPE, PredefinedGenericTypes.INT_TYPE));

        InstanceOfExpression condition = new InstanceOfExpression();
        condition.setValue(Identifier.valueOf(null, "x"));
        condition.setRefType(XLangTypeHelper.buildTypeNode(PredefinedGenericTypes.STRING_TYPE));

        Map<String, IGenericType> narrowed = UnionTypeNarrower.collectNarrowedTypes(condition, false, state);

        // false 分支：从 string|int 中移除 string，只剩 int
        assertEquals(1, narrowed.size());
        assertEquals(PredefinedGenericTypes.INT_TYPE, narrowed.get("x"));
    }

    @Test
    public void testTypeofFalseBranchRemovesStringFromDeclaredUnion() {
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.STRING_TYPE, PredefinedGenericTypes.INT_TYPE));

        TypeOfExpression typeOf = new TypeOfExpression();
        typeOf.setArgument(Identifier.valueOf(null, "x"));

        BinaryExpression condition = new BinaryExpression();
        condition.setOperator(XLangOperator.EQ);
        condition.setLeft(typeOf);
        Literal stringLit = new Literal();
        stringLit.setValue("string");
        condition.setRight(stringLit);

        Map<String, IGenericType> narrowed = UnionTypeNarrower.collectNarrowedTypes(condition, false, state);

        assertEquals(1, narrowed.size());
        assertEquals(PredefinedGenericTypes.INT_TYPE, narrowed.get("x"));
    }

    @Test
    public void testStringAddUsesTypeNameNotIdentity() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        // resolved 的 java.lang.String 类型，不是 PredefinedGenericTypes.STRING_TYPE 单例
        state.setVariableType("s",
                io.nop.core.reflect.ReflectionManager.instance().buildRawType(java.lang.String.class));

        BinaryExpression expr = new BinaryExpression();
        expr.setOperator(XLangOperator.ADD);
        expr.setLeft(Identifier.valueOf(null, "s"));
        expr.setRight(literal(1));

        ReturnTypeInfo result = processor.processBinaryExpression(expr, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    // ==================== Phase 2（plan 348）：call 实参校验 ====================

    private IGenericType functionType(IGenericType returnType, IGenericType... argTypes) {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (int i = 0; i < argTypes.length; i++) {
            names.add("arg" + i);
        }
        return new io.nop.core.type.impl.GenericFunctionTypeImpl(
                java.util.Collections.emptyList(), names, java.util.Arrays.asList(argTypes), returnType);
    }

    @Test
    public void testCallWithMatchingArgumentsProducesNoError() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("f", functionType(PredefinedGenericTypes.INT_TYPE,
                PredefinedGenericTypes.STRING_TYPE));

        CallExpression call = new CallExpression();
        call.setCallee(Identifier.valueOf(null, "f"));
        call.setArguments(java.util.Collections.singletonList(literal("x")));

        processor.processCallExpression(call, state);

        assertFalse(processor.getErrors().hasErrors());
    }

    @Test
    public void testCallWithWrongArgumentCountProducesError() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("f", functionType(PredefinedGenericTypes.INT_TYPE,
                PredefinedGenericTypes.STRING_TYPE));

        CallExpression call = new CallExpression();
        call.setCallee(Identifier.valueOf(null, "f"));
        call.setArguments(java.util.Arrays.asList(literal("x"), literal(1)));

        processor.processCallExpression(call, state);

        assertTrue(processor.getErrors().hasErrors());
        assertEquals(1, processor.getErrors().getErrors().size());
    }

    @Test
    public void testCallWithIncompatibleArgumentTypeProducesError() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("f", functionType(PredefinedGenericTypes.INT_TYPE,
                PredefinedGenericTypes.STRING_TYPE));

        CallExpression call = new CallExpression();
        call.setCallee(Identifier.valueOf(null, "f"));
        call.setArguments(java.util.Collections.singletonList(
                Identifier.valueOf(null, "n")));
        state.setVariableType("n", PredefinedGenericTypes.MAP_TYPE);

        processor.processCallExpression(call, state);

        assertTrue(processor.getErrors().hasErrors());
    }

    /**
     * 裁定记录（plan 348 Phase 2）：CallExpression.getArguments() 的类型是 List&lt;Expression&gt;，
     * 而 SpreadElement 继承 XLangASTNode 而非 Expression——call 实参位置的 spread 在当前 AST 中不可表示，
     * 因此 call 校验不做 spread 展开分支。本测试固化该裁定：任何实参都是普通 Expression。
     */
    @Test
    public void testCallArgumentsArePlainExpressionsByAstContract() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("f", functionType(PredefinedGenericTypes.INT_TYPE,
                PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.INT_TYPE));

        CallExpression call = new CallExpression();
        call.setCallee(Identifier.valueOf(null, "f"));
        call.setArguments(java.util.Arrays.asList(literal(1), Identifier.valueOf(null, "n")));
        state.setVariableType("n", PredefinedGenericTypes.INT_TYPE);

        processor.processCallExpression(call, state);

        assertFalse(processor.getErrors().hasErrors());
    }

    // ==================== Phase 3（plan 348）：AST 覆盖补齐 ====================

    @Test
    public void testForRangeBindsLoopVariableToInt() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ForRangeStatement stmt = new ForRangeStatement();
        stmt.setBegin(literal(0));
        stmt.setEnd(literal(10));
        stmt.setVar(Identifier.valueOf(null, "i"));
        stmt.setBody(Identifier.valueOf(null, "i"));

        ReturnTypeInfo result = processor.processForRangeStatement(stmt, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, stmt.getVar().getReturnTypeInfo());
    }

    @Test
    public void testForRangePromotesDoubleBounds() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        ForRangeStatement stmt = new ForRangeStatement();
        stmt.setBegin(literal(0.5));
        stmt.setEnd(literal(1.5));
        stmt.setVar(Identifier.valueOf(null, "x"));
        stmt.setBody(Identifier.valueOf(null, "x"));

        processor.processForRangeStatement(stmt, new TypeInferenceState());

        assertEquals(PredefinedGenericTypes.DOUBLE_TYPE, stmt.getVar().getReturnTypeInfo());
    }

    @Test
    public void testForRangeBodyAssignmentsPropagate() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", PredefinedGenericTypes.INT_TYPE);

        ForRangeStatement stmt = new ForRangeStatement();
        stmt.setBegin(literal(0));
        stmt.setEnd(literal(10));
        stmt.setVar(Identifier.valueOf(null, "i"));
        stmt.setBody(AssignmentExpression.valueOf(null, Identifier.valueOf(null, "x"),
                XLangOperator.ASSIGN, literal("s")));

        processor.processForRangeStatement(stmt, state);

        IGenericType type = state.getVariableType("x");
        assertTrue(type instanceof IUnionType);
        assertUnionContains(type, PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.STRING_TYPE);
    }

    @Test
    public void testEvalExpressionReturnsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        EvalExpression expr = new EvalExpression();
        expr.setLang("js");
        expr.setSource(literal("1 + 1"));

        ReturnTypeInfo result = processor.processEvalExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testCustomExpressionReturnsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        CustomExpression expr = new CustomExpression();
        expr.setSource("xxx");

        ReturnTypeInfo result = processor.processCustomExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testTemplateExpressionReturnsString() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        TemplateExpression expr = new TemplateExpression();
        expr.setPrefix("${");
        expr.setPostfix("}");
        expr.setExpressions(java.util.Collections.singletonList(literal("x")));

        ReturnTypeInfo result = processor.processTemplateExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testMacroExpressionReturnsAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        MacroExpression expr = new MacroExpression();
        expr.setExpr(literal(1));

        ReturnTypeInfo result = processor.processMacroExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testClassDefinitionRegistersMethodTypes() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        ParameterDeclaration param = XLangASTBuilder.paramDecl(null, "a", PredefinedGenericTypes.INT_TYPE);
        BlockStatement body = new BlockStatement();
        body.setBody(java.util.Collections.singletonList(
                ReturnStatement.valueOf(null, Identifier.valueOf(null, "a"))));

        FunctionDeclaration method = new FunctionDeclaration();
        method.setName(Identifier.valueOf(null, "getValue"));
        method.setParams(java.util.Collections.singletonList(param));
        method.setBody(body);

        ClassDefinition cls = new ClassDefinition();
        cls.setName(Identifier.valueOf(null, "MyClass"));
        cls.setMethods(java.util.Collections.singletonList(method));

        processor.processClassDefinition(cls, state);

        IGenericType methodType = state.getVariableType("getValue");
        assertNotNull(methodType);
        assertTrue(methodType.isFunction());
        assertEquals(PredefinedGenericTypes.INT_TYPE, methodType.getFuncReturnType());
    }

    @Test
    public void testEnumDeclarationNotSkipped() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        EnumMember member = new EnumMember();
        member.setName(Identifier.valueOf(null, "RED"));
        member.setValue(literal(1));

        EnumDeclaration decl = new EnumDeclaration();
        decl.setName(Identifier.valueOf(null, "Color"));
        decl.setMembers(java.util.Collections.singletonList(member));

        ReturnTypeInfo result = processor.processEnumDeclaration(decl, state);

        assertNotNull(result);
        // 枚举名保守注册（非 resolved 类型），但不再是整棵跳过
        assertNotNull(state.getVariableType("Color"));
        assertEquals(PredefinedGenericTypes.INT_TYPE, processor.processEnumMember(member, state).getReturnType());
    }

    @Test
    public void testNewExpressionResolvesNamedTypeByReflection() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        NewExpression expr = new NewExpression();
        expr.setCallee(TypeNameNode.valueOf(null, "java.lang.StringBuilder"));
        expr.setArguments(java.util.Collections.emptyList());

        ReturnTypeInfo result = processor.processNewExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals("java.lang.StringBuilder", result.getReturnType().getTypeName());
    }

    @Test
    public void testNewExpressionUnresolvableNameStaysAny() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();

        NewExpression expr = new NewExpression();
        expr.setCallee(TypeNameNode.valueOf(null, "not.a.RealClass"));
        expr.setArguments(java.util.Collections.emptyList());

        ReturnTypeInfo result = processor.processNewExpression(expr, new TypeInferenceState());

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.ANY_TYPE, result.getReturnType());
    }

    @Test
    public void testComputedMemberOnListYieldsElementType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("items", GenericTypeHelper.buildListType(PredefinedGenericTypes.INT_TYPE));

        MemberExpression member = new MemberExpression();
        member.setObject(Identifier.valueOf(null, "items"));
        member.setProperty(literal(0));
        member.setComputed(true);

        ReturnTypeInfo result = processor.processMemberExpression(member, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.INT_TYPE, result.getReturnType());
    }

    @Test
    public void testComputedMemberOnMapYieldsValueType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("m", GenericTypeHelper.buildMapType(PredefinedGenericTypes.STRING_TYPE));

        MemberExpression member = new MemberExpression();
        member.setObject(Identifier.valueOf(null, "m"));
        member.setProperty(literal("key"));
        member.setComputed(true);

        ReturnTypeInfo result = processor.processMemberExpression(member, state);

        assertNotNull(result);
        assertEquals(PredefinedGenericTypes.STRING_TYPE, result.getReturnType());
    }

    @Test
    public void testImportDeclarationMakesSpecifierOverridesReachable() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        ImportDefaultSpecifier spec = new ImportDefaultSpecifier();
        spec.setLocal(Identifier.valueOf(null, "foo"));

        ImportDeclaration decl = new ImportDeclaration();
        decl.setSource(literal("/my-module"));
        decl.setSpecifiers(java.util.Collections.singletonList(spec));

        processor.processImportDeclaration(decl, state);

        // specifier 覆写经 ImportDeclaration 递归可达，局部名已注册
        assertEquals(PredefinedGenericTypes.ANY_TYPE, state.getVariableType("foo"));
    }

    @Test
    public void testExportDeclarationProcessesInnerDeclaration() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        VariableDeclarator decl = new VariableDeclarator();
        decl.setId(Identifier.valueOf(null, "x"));
        decl.setInit(literal("s"));
        VariableDeclaration varDecl = new VariableDeclaration();
        varDecl.setDeclarators(java.util.Collections.singletonList(decl));

        ExportDeclaration export = new ExportDeclaration();
        export.setDeclaration(varDecl);

        processor.processExportDeclaration(export, state);

        assertEquals(PredefinedGenericTypes.STRING_TYPE, state.getVariableType("x"));
    }

    // ==================== Phase 4（plan 348）：窄化语义修正 ====================

    @Test
    public void testTypeofObjectDoesNotNarrow() {
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.STRING_TYPE, PredefinedGenericTypes.INT_TYPE));

        TypeOfExpression typeOf = new TypeOfExpression();
        typeOf.setArgument(Identifier.valueOf(null, "x"));

        BinaryExpression condition = new BinaryExpression();
        condition.setOperator(XLangOperator.EQ);
        condition.setLeft(typeOf);
        Literal objLit = new Literal();
        objLit.setValue("object");
        condition.setRight(objLit);

        Map<String, IGenericType> narrowed = UnionTypeNarrower.collectNarrowedTypes(condition, true, state);

        // typeof 'object' 假设过强，不产生窄化
        assertFalse(narrowed.containsKey("x"));
    }

    @Test
    public void testEqualsTrueNarrowsToBoolean() {
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.BOOLEAN_TYPE, PredefinedGenericTypes.STRING_TYPE));

        BinaryExpression condition = new BinaryExpression();
        condition.setOperator(XLangOperator.EQ);
        condition.setLeft(Identifier.valueOf(null, "x"));
        condition.setRight(literal(true));

        Map<String, IGenericType> narrowed = UnionTypeNarrower.collectNarrowedTypes(condition, true, state);

        assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, narrowed.get("x"));
    }

    @Test
    public void testNotEqualsTrueRemovesBooleanFromUnion() {
        TypeInferenceState state = new TypeInferenceState();
        state.setVariableType("x", createUnionType(
                PredefinedGenericTypes.BOOLEAN_TYPE, PredefinedGenericTypes.STRING_TYPE));

        BinaryExpression condition = new BinaryExpression();
        condition.setOperator(XLangOperator.EQ);
        condition.setLeft(Identifier.valueOf(null, "x"));
        condition.setRight(literal(true));

        Map<String, IGenericType> narrowed = UnionTypeNarrower.collectNarrowedTypes(condition, false, state);

        assertEquals(PredefinedGenericTypes.STRING_TYPE, narrowed.get("x"));
    }

    @Test
    public void testIfElseSingleBranchAssignmentMergesNull() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();

        // if (c) { x = 1 } else { 2 } —— x 只在 then 分支赋值且无外层声明，合并类型应并入 null
        IfStatement stmt = new IfStatement();
        stmt.setTest(literal(true));
        stmt.setConsequent(AssignmentExpression.valueOf(null, Identifier.valueOf(null, "x"),
                XLangOperator.ASSIGN, literal(1)));
        stmt.setAlternate(literal(2));

        processor.processIfStatement(stmt, state);

        IGenericType type = state.getVariableType("x");
        assertTrue(type instanceof IUnionType);
        assertUnionContains(type, PredefinedGenericTypes.INT_TYPE, PredefinedGenericTypes.NULL_TYPE);
    }

    // ==================== Phase 5（plan 348）：端到端验证 ====================

    /**
     * 端到端：从 parser 入口（SimpleExprParser → XLangCompileTool.buildExecutable →
     * XLangExprParser 集成点）走完整推导路径，证明类型推导在真实编译链路上被调用，
     * 而不只是手搓 AST 的单元测试。collector 的 errors 断言在单元级覆盖（processor 内部实例无法从外部获取）。
     */
    @Test
    public void testTypeInferenceEndToEndThroughParser() {
        boolean original = CFG_XLANG_TYPE_INFERENCE_ENABLED.get();
        try {
            AppConfig.getConfigProvider().updateConfigValue(CFG_XLANG_TYPE_INFERENCE_ENABLED, true);

            Expression addExpr = io.nop.xlang.expr.simple.SimpleExprParser.newDefault()
                    .parseExpr(null, "'a' + 1");
            XLang.newCompileTool().allowUnregisteredScopeVar(true).buildExecutable(addExpr);
            assertEquals(PredefinedGenericTypes.STRING_TYPE, addExpr.getReturnTypeInfo());

            Expression cmpExpr = io.nop.xlang.expr.simple.SimpleExprParser.newDefault()
                    .parseExpr(null, "1 < 2");
            XLang.newCompileTool().allowUnregisteredScopeVar(true).buildExecutable(cmpExpr);
            assertEquals(PredefinedGenericTypes.BOOLEAN_TYPE, cmpExpr.getReturnTypeInfo());
        } finally {
            AppConfig.getConfigProvider().updateConfigValue(CFG_XLANG_TYPE_INFERENCE_ENABLED, original);
        }
    }

    private Literal literal(Object value) {
        Literal literal = new Literal();
        literal.setValue(value);
        return literal;
    }

    private ObjectExpression objectExpressionWithSingleProperty(String key, Expression value) {
        PropertyAssignment property = new PropertyAssignment();
        property.setKey(literal(key));
        property.setValue(value);
        return ObjectExpression.valueOf(null, java.util.Collections.singletonList(property));
    }

    private void assertUnionContains(IGenericType type, IGenericType... expectedTypes) {
        assertTrue(type instanceof IUnionType);
        java.util.List<IGenericType> subTypes = ((IUnionType) type).getSubTypes();
        for (IGenericType expectedType : expectedTypes) {
            assertTrue(subTypes.stream().anyMatch(t -> t.getTypeName().equals(expectedType.getTypeName())));
        }
    }

    private IGenericType createUnionType(IGenericType... types) {
        return new io.nop.core.type.impl.GenericUnionTypeImpl(java.util.Arrays.asList(types));
    }

    @Test
    public void testConfigDisabled() {
        boolean originalValue = CFG_XLANG_TYPE_INFERENCE_ENABLED.get();
        try {
            AppConfig.getConfigProvider().updateConfigValue(CFG_XLANG_TYPE_INFERENCE_ENABLED, false);
            assertFalse(CFG_XLANG_TYPE_INFERENCE_ENABLED.get());

            // T7 反向验证：缺省开启后显式关闭路径——关闭时编译行为与开启前一致，
            // 不做类型推导（无 returnTypeInfo 标注），且不产生推导 WARN（软失败不触发）
            Expression addExpr = io.nop.xlang.expr.simple.SimpleExprParser.newDefault()
                    .parseExpr(null, "'a' + 1");
            XLang.newCompileTool().allowUnregisteredScopeVar(true).buildExecutable(addExpr);
            assertNull(addExpr.getReturnTypeInfo());
        } finally {
            AppConfig.getConfigProvider().updateConfigValue(CFG_XLANG_TYPE_INFERENCE_ENABLED, originalValue);
        }
    }

    @Test
    public void testConfigEnabled() {
        boolean originalValue = CFG_XLANG_TYPE_INFERENCE_ENABLED.get();
        try {
            AppConfig.getConfigProvider().updateConfigValue(CFG_XLANG_TYPE_INFERENCE_ENABLED, true);
            assertTrue(CFG_XLANG_TYPE_INFERENCE_ENABLED.get());
        } finally {
            AppConfig.getConfigProvider().updateConfigValue(CFG_XLANG_TYPE_INFERENCE_ENABLED, originalValue);
        }
    }

    // ==================== T5-a/b/c（roadmap 引擎误报修复批）回归测试 ====================

    private IGenericType classType(String className) {
        return new io.nop.core.type.impl.GenericClassTypeImpl(
                io.nop.core.type.GenericClassKind.CLASS, className, null, null, null);
    }

    private IGenericType nullClassType() {
        return classType("io.nop.commons.lang.Null");
    }

    private ReturnTypeInfo returnOfType(TypeInferenceProcessor processor, TypeInferenceState state,
            String varName, IGenericType varType) {
        state.setVariableType(varName, varType);
        ReturnStatement stmt = ReturnStatement.valueOf(null, Identifier.valueOf(null, varName));
        return processor.processReturnStatement(stmt, state);
    }

    /**
     * T5-a：void 期望 vs java.lang.Void 实际（装箱归一）不应报错
     */
    @Test
    public void testVoidBoxingCompatible() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.PRIMITIVE_VOID_TYPE);

        returnOfType(processor, state, "v", classType("java.lang.Void"));

        assertFalse(processor.getErrors().hasErrors());
    }

    /**
     * T5-a 反例：void 期望 vs String 实际仍必须报错（归一化不弱化检查）
     */
    @Test
    public void testVoidMismatchStillReported() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.PRIMITIVE_VOID_TYPE);

        returnOfType(processor, state, "v", PredefinedGenericTypes.STRING_TYPE);

        assertTrue(processor.getErrors().hasErrors());
    }

    /**
     * T5-a：null 字面量可赋引用类型期望
     */
    @Test
    public void testNullAssignableToReferenceType() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.BOOLEAN_TYPE);

        returnOfType(processor, state, "v", nullClassType());

        assertFalse(processor.getErrors().hasErrors());
    }

    /**
     * T5-a 反例：null 赋 primitive 期望仍必须报错
     */
    @Test
    public void testNullNotAssignableToPrimitive() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.PRIMITIVE_BOOLEAN_TYPE);

        returnOfType(processor, state, "v", nullClassType());

        assertTrue(processor.getErrors().hasErrors());
    }

    /**
     * T5-b：Null|Boolean union 赋 boolean primitive 应解箱兼容（成员逐一判定）
     */
    @Test
    public void testNullUnionAssignableToPrimitive() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.PRIMITIVE_BOOLEAN_TYPE);

        IGenericType unionType = new io.nop.core.type.impl.GenericUnionTypeImpl(
                java.util.Arrays.asList(nullClassType(), PredefinedGenericTypes.BOOLEAN_TYPE));
        returnOfType(processor, state, "v", unionType);

        assertFalse(processor.getErrors().hasErrors());
    }

    /**
     * T5-b 反例：Null|String union 赋 boolean primitive 仍必须报错
     */
    @Test
    public void testNullStringUnionNotAssignableToBoolean() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.PRIMITIVE_BOOLEAN_TYPE);

        IGenericType unionType = new io.nop.core.type.impl.GenericUnionTypeImpl(
                java.util.Arrays.asList(nullClassType(), PredefinedGenericTypes.STRING_TYPE));
        returnOfType(processor, state, "v", unionType);

        assertTrue(processor.getErrors().hasErrors());
    }

    /**
     * T5-b：Boolean 包装类赋 boolean primitive（拆箱）兼容
     */
    @Test
    public void testBooleanBoxToPrimitiveCompatible() {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        state.setCurrentReturnType(PredefinedGenericTypes.PRIMITIVE_BOOLEAN_TYPE);

        returnOfType(processor, state, "v", PredefinedGenericTypes.BOOLEAN_TYPE);

        assertFalse(processor.getErrors().hasErrors());
    }

    private FunctionDeclaration defaultParamFunction(String name, ParameterDeclaration... params) {
        FunctionDeclaration fn = new FunctionDeclaration();
        fn.setName(Identifier.valueOf(null, name));
        fn.setParams(java.util.Arrays.asList(params));
        ReturnStatement ret = ReturnStatement.valueOf(null, literal(1));
        BlockStatement body = new BlockStatement();
        body.setBody(java.util.Collections.singletonList(ret));
        fn.setBody(body);
        return fn;
    }

    private ParameterDeclaration param(String name, boolean withDefault) {
        ParameterDeclaration p = new ParameterDeclaration();
        p.setName(Identifier.valueOf(null, name));
        if (withDefault) {
            p.setInitializer(literal(1));
        }
        return p;
    }

    private CallExpression callTo(String name, int argCount) {
        CallExpression call = new CallExpression();
        call.setCallee(Identifier.valueOf(null, name));
        java.util.List<Expression> args = new java.util.ArrayList<>();
        for (int i = 0; i < argCount; i++) {
            args.add(literal(i));
        }
        call.setArguments(args);
        return call;
    }

    private TypeInferenceProcessor processProgram(FunctionDeclaration fn, CallExpression call) {
        TypeInferenceProcessor processor = new TypeInferenceProcessor();
        TypeInferenceState state = new TypeInferenceState();
        Program program = new Program();
        program.setBody(java.util.Arrays.asList(fn, call));
        processor.processProgram(program, state);
        return processor;
    }

    /**
     * T5-c：default params 使 f(2)（少于形参个数）不报 arity 错误
     */
    @Test
    public void testDefaultParamsAcceptsFewerArgs() {
        FunctionDeclaration fn = defaultParamFunction("f", param("a", false), param("b", true));
        CallExpression call = callTo("f", 1);

        TypeInferenceProcessor processor = processProgram(fn, call);

        assertFalse(processor.getErrors().hasErrors());
    }

    /**
     * T5-c：f(1,2) 满参调用不报 arity 错误
     */
    @Test
    public void testDefaultParamsAcceptsFullArgs() {
        FunctionDeclaration fn = defaultParamFunction("f", param("a", false), param("b", true));
        CallExpression call = callTo("f", 2);

        TypeInferenceProcessor processor = processProgram(fn, call);

        assertFalse(processor.getErrors().hasErrors());
    }

    /**
     * T5-c 反例：超出定义个数（f(1,2,3)）仍必须报错（对齐运行时 too-many-args）
     */
    @Test
    public void testTooManyArgsStillReported() {
        FunctionDeclaration fn = defaultParamFunction("f", param("a", false), param("b", true));
        CallExpression call = callTo("f", 3);

        TypeInferenceProcessor processor = processProgram(fn, call);

        assertTrue(processor.getErrors().hasErrors());
    }

    /**
     * T5-c 反例：无 default params 时少于形参个数仍必须报错
     */
    @Test
    public void testTooFewArgsWithoutDefaultsStillReported() {
        FunctionDeclaration fn = defaultParamFunction("f", param("a", false), param("b", false));
        CallExpression call = callTo("f", 1);

        TypeInferenceProcessor processor = processProgram(fn, call);

        assertTrue(processor.getErrors().hasErrors());
    }
}
