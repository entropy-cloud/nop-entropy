/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.api.core.beans.TreeBean;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.component.AbstractComponentModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Authoring DTO for constraint rule nodes ({@code /nop/schema/constraint/constraint-rule.xdef}).
 * The same bean class represents every rule node tag; the parsed tag name is recorded in
 * {@link #getType()}:
 * {@code constraint}, {@code check}, {@code allOf}, {@code anyOf}, {@code exactlyOne}, {@code not},
 * {@code cases}, {@code case}, {@code else}, {@code let}, {@code ref}, {@code focus},
 * {@code forEach}, {@code collectionCheck}.
 *
 * <p>The {@code <when>} guard child and the {@code <expr>} predicate/value child are captured as
 * lists on purpose: the xdef layer structurally rejects duplicates, and the compiler defensively
 * rejects any programmatic model that carries more than one ({@code at most one when per rule},
 * {@code check with exactly one predicate child}). The {@code <filter>} child reuses the existing
 * filter-bean ({@code TreeBean}); no second filter DSL is introduced. Attribute shorthands
 * ({@code when=} / {@code expr=}) are not part of the authoring surface and are rejected at parse
 * time. Semantic validation (combinator cardinality, ref/fact/derived resolution, purity, typing)
 * is compiler work (roadmap WI2). See {@code ai-dev/design/nop-constraint/03-dsl-and-xdef.md}.</p>
 */
public class ConstraintRuleDsl extends AbstractComponentModel implements ConstraintDslNode {

    public static final String TYPE_CONSTRAINT = "constraint";
    public static final String TYPE_CHECK = "check";
    public static final String TYPE_ALL_OF = "allOf";
    public static final String TYPE_ANY_OF = "anyOf";
    public static final String TYPE_EXACTLY_ONE = "exactlyOne";
    public static final String TYPE_NOT = "not";
    public static final String TYPE_CASES = "cases";
    public static final String TYPE_CASE = "case";
    public static final String TYPE_ELSE = "else";
    public static final String TYPE_LET = "let";
    public static final String TYPE_REF = "ref";
    public static final String TYPE_FOCUS = "focus";
    public static final String TYPE_FOR_EACH = "forEach";
    public static final String TYPE_COLLECTION_CHECK = "collectionCheck";

    private String type;
    private String id;
    private String code;
    private String message;
    private String severity;

    private String set;
    private String name;
    private String target;
    private String collection;
    private String var;
    private String index;
    private String kind;
    private String key;
    private String value;
    private String op;
    private Integer min;
    private Integer max;
    private boolean ignoreNull;
    private String keyMissing;
    private String equivalence;
    private String comparator;
    private String direction;
    private String nullPolicy;

    private ConstraintExprDsl when;
    private ConstraintExprDsl expr;
    private TreeBean filter;
    private List<RefArgsDsl> args = new ArrayList<>();

    private ConstraintRuleDsl check;
    private List<ConstraintRuleDsl> allOf = new ArrayList<>();
    private List<ConstraintRuleDsl> anyOf = new ArrayList<>();
    private List<ConstraintRuleDsl> exactlyOne = new ArrayList<>();
    private ConstraintRuleDsl not;
    private List<ConstraintRuleDsl> cases = new ArrayList<>();
    private ConstraintRuleDsl caseRule;
    private ConstraintRuleDsl elseRule;
    private ConstraintRuleDsl let;
    private ConstraintRuleDsl ref;
    private ConstraintRuleDsl focus;
    private ConstraintRuleDsl forEach;
    private ConstraintRuleDsl collectionCheck;

    public String getType() {
        return type;
    }

    public void setType(String type) {
        checkAllowChange();
        this.type = type;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        checkAllowChange();
        this.id = id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        checkAllowChange();
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        checkAllowChange();
        this.message = message;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        checkAllowChange();
        this.severity = severity;
    }

    public String getSet() {
        return set;
    }

    public void setSet(String set) {
        checkAllowChange();
        this.set = set;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        checkAllowChange();
        this.name = name;
    }

    public String getTarget() {
        return target;
    }

    public void setTarget(String target) {
        checkAllowChange();
        this.target = target;
    }

    public String getCollection() {
        return collection;
    }

    public void setCollection(String collection) {
        checkAllowChange();
        this.collection = collection;
    }

    public String getVar() {
        return var;
    }

    public void setVar(String var) {
        checkAllowChange();
        this.var = var;
    }

    public String getIndex() {
        return index;
    }

    public void setIndex(String index) {
        checkAllowChange();
        this.index = index;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        checkAllowChange();
        this.kind = kind;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        checkAllowChange();
        this.key = key;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        checkAllowChange();
        this.value = value;
    }

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        checkAllowChange();
        this.op = op;
    }

    public Integer getMin() {
        return min;
    }

    public void setMin(Integer min) {
        checkAllowChange();
        this.min = min;
    }

    public Integer getMax() {
        return max;
    }

    public void setMax(Integer max) {
        checkAllowChange();
        this.max = max;
    }

    public boolean isIgnoreNull() {
        return ignoreNull;
    }

    public void setIgnoreNull(boolean ignoreNull) {
        checkAllowChange();
        this.ignoreNull = ignoreNull;
    }

    public String getKeyMissing() {
        return keyMissing;
    }

    public void setKeyMissing(String keyMissing) {
        checkAllowChange();
        this.keyMissing = keyMissing;
    }

    public String getEquivalence() {
        return equivalence;
    }

    public void setEquivalence(String equivalence) {
        checkAllowChange();
        this.equivalence = equivalence;
    }

    public String getComparator() {
        return comparator;
    }

    public void setComparator(String comparator) {
        checkAllowChange();
        this.comparator = comparator;
    }

    public String getDirection() {
        return direction;
    }

    public void setDirection(String direction) {
        checkAllowChange();
        this.direction = direction;
    }

    public String getNullPolicy() {
        return nullPolicy;
    }

    public void setNullPolicy(String nullPolicy) {
        checkAllowChange();
        this.nullPolicy = nullPolicy;
    }

    public ConstraintExprDsl getWhen() {
        return when;
    }

    public void setWhen(ConstraintExprDsl when) {
        checkAllowChange();
        this.when = when;
    }

    public ConstraintExprDsl getExpr() {
        return expr;
    }

    public void setExpr(ConstraintExprDsl expr) {
        checkAllowChange();
        this.expr = expr;
    }

    public TreeBean getFilter() {
        return filter;
    }

    public void setFilter(TreeBean filter) {
        checkAllowChange();
        this.filter = filter;
    }

    public List<RefArgsDsl> getArgs() {
        return args;
    }

    public void setArgs(List<RefArgsDsl> args) {
        checkAllowChange();
        this.args = args == null ? new ArrayList<>() : new ArrayList<>(args);
    }

    public ConstraintRuleDsl getCheck() {
        return check;
    }

    public void setCheck(ConstraintRuleDsl check) {
        checkAllowChange();
        this.check = check;
    }

    public List<ConstraintRuleDsl> getAllOf() {
        return allOf;
    }

    public void setAllOf(List<ConstraintRuleDsl> allOf) {
        checkAllowChange();
        this.allOf = allOf == null ? new ArrayList<>() : new ArrayList<>(allOf);
    }

    public List<ConstraintRuleDsl> getAnyOf() {
        return anyOf;
    }

    public void setAnyOf(List<ConstraintRuleDsl> anyOf) {
        checkAllowChange();
        this.anyOf = anyOf == null ? new ArrayList<>() : new ArrayList<>(anyOf);
    }

    public List<ConstraintRuleDsl> getExactlyOne() {
        return exactlyOne;
    }

    public void setExactlyOne(List<ConstraintRuleDsl> exactlyOne) {
        checkAllowChange();
        this.exactlyOne = exactlyOne == null ? new ArrayList<>() : new ArrayList<>(exactlyOne);
    }

    public ConstraintRuleDsl getNot() {
        return not;
    }

    public void setNot(ConstraintRuleDsl not) {
        checkAllowChange();
        this.not = not;
    }

    public List<ConstraintRuleDsl> getCases() {
        return cases;
    }

    public void setCases(List<ConstraintRuleDsl> cases) {
        checkAllowChange();
        this.cases = cases == null ? new ArrayList<>() : new ArrayList<>(cases);
    }

    public ConstraintRuleDsl getCase() {
        return caseRule;
    }

    public void setCase(ConstraintRuleDsl caseRule) {
        checkAllowChange();
        this.caseRule = caseRule;
    }

    public ConstraintRuleDsl getElse() {
        return elseRule;
    }

    public void setElse(ConstraintRuleDsl elseRule) {
        checkAllowChange();
        this.elseRule = elseRule;
    }

    public ConstraintRuleDsl getLet() {
        return let;
    }

    public void setLet(ConstraintRuleDsl let) {
        checkAllowChange();
        this.let = let;
    }

    public ConstraintRuleDsl getRef() {
        return ref;
    }

    public void setRef(ConstraintRuleDsl ref) {
        checkAllowChange();
        this.ref = ref;
    }

    public ConstraintRuleDsl getFocus() {
        return focus;
    }

    public void setFocus(ConstraintRuleDsl focus) {
        checkAllowChange();
        this.focus = focus;
    }

    public ConstraintRuleDsl getForEach() {
        return forEach;
    }

    public void setForEach(ConstraintRuleDsl forEach) {
        checkAllowChange();
        this.forEach = forEach;
    }

    public ConstraintRuleDsl getCollectionCheck() {
        return collectionCheck;
    }

    public void setCollectionCheck(ConstraintRuleDsl collectionCheck) {
        checkAllowChange();
        this.collectionCheck = collectionCheck;
    }

    @Override
    public void freeze(boolean cascade) {
        super.freeze(cascade);
        if (cascade) {
            if (when != null)
                when.freeze(true);
            if (expr != null)
                expr.freeze(true);
            freezeAll(args);
            freezeRule(check);
            freezeAll(allOf);
            freezeAll(anyOf);
            freezeAll(exactlyOne);
            freezeAll(cases);
            freezeRule(not);
            freezeRule(caseRule);
            freezeRule(elseRule);
            freezeRule(let);
            freezeRule(ref);
            freezeRule(focus);
            freezeRule(forEach);
            freezeRule(collectionCheck);
        }
    }

    private void freezeAll(List<? extends AbstractComponentModel> children) {
        if (children == null)
            return;
        for (AbstractComponentModel child : children) {
            if (child != null)
                child.freeze(true);
        }
    }

    private void freezeRule(AbstractComponentModel child) {
        if (child != null)
            child.freeze(true);
    }

    /**
     * The single combinator child that forms the body of {@code not}/{@code focus}/{@code forEach}/
     * {@code let}/{@code case} nodes; null when this rule carries no body child. More than one body
     * child is a compiler error, not a silent pick.
     */
    public List<ConstraintRuleDsl> bodyChildren() {
        List<ConstraintRuleDsl> bodies = new ArrayList<>();
        addIfNotNull(bodies, check);
        addIfNotNull(bodies, not);
        addIfNotNull(bodies, let);
        addIfNotNull(bodies, ref);
        addIfNotNull(bodies, focus);
        addIfNotNull(bodies, forEach);
        addIfNotNull(bodies, collectionCheck);
        addIfNotNull(bodies, caseRule);
        addIfNotNull(bodies, elseRule);
        if (allOf != null && !allOf.isEmpty())
            bodies.add(ruleListWrapper(TYPE_ALL_OF, allOf));
        if (anyOf != null && !anyOf.isEmpty())
            bodies.add(ruleListWrapper(TYPE_ANY_OF, anyOf));
        if (exactlyOne != null && !exactlyOne.isEmpty())
            bodies.add(ruleListWrapper(TYPE_EXACTLY_ONE, exactlyOne));
        if (cases != null && !cases.isEmpty())
            bodies.add(ruleListWrapper(TYPE_CASES, cases));
        return bodies;
    }

    private ConstraintRuleDsl ruleListWrapper(String type, List<ConstraintRuleDsl> children) {
        ConstraintRuleDsl wrapper = new ConstraintRuleDsl();
        wrapper.setType(type);
        wrapper.setChildrenOfType(type, children);
        return wrapper;
    }

    private void setChildrenOfType(String type, List<ConstraintRuleDsl> children) {
        switch (type) {
            case TYPE_ALL_OF:
                setAllOf(children);
                break;
            case TYPE_ANY_OF:
                setAnyOf(children);
                break;
            case TYPE_EXACTLY_ONE:
                setExactlyOne(children);
                break;
            case TYPE_CASES:
                setCases(children);
                break;
            default:
                throw new IllegalArgumentException("Unknown rule list type: " + type);
        }
    }

    private void addIfNotNull(List<ConstraintRuleDsl> list, ConstraintRuleDsl child) {
        if (child != null)
            list.add(child);
    }

    public XNode toNode() {
        String tagName = type == null ? TYPE_CONSTRAINT : type;
        XNode node = XNode.make(getLocation(), tagName);
        writeAttrs(node);
        if (when != null) {
            XNode whenNode = when.toNode();
            whenNode.setTagName("when");
            node.appendChild(whenNode);
        }
        if (expr != null)
            node.appendChild(expr.toNode());
        if (filter != null)
            node.appendChild(XNode.fromTreeBean(filter));
        writeChildArgs(node);
        if (check != null)
            node.appendChild(check.toNode());
        if (not != null)
            node.appendChild(not.toNode());
        if (let != null)
            node.appendChild(let.toNode());
        if (ref != null)
            node.appendChild(ref.toNode());
        if (focus != null)
            node.appendChild(focus.toNode());
        if (forEach != null)
            node.appendChild(forEach.toNode());
        if (collectionCheck != null)
            node.appendChild(collectionCheck.toNode());
        if (caseRule != null)
            node.appendChild(caseRule.toNode());
        if (elseRule != null)
            node.appendChild(elseRule.toNode());
        writeRuleList(node, TYPE_ALL_OF, allOf);
        writeRuleList(node, TYPE_ANY_OF, anyOf);
        writeRuleList(node, TYPE_EXACTLY_ONE, exactlyOne);
        writeRuleList(node, TYPE_CASES, cases);
        return node;
    }

    private void writeAttrs(XNode node) {
        setAttrIfNotNull(node, "id", id);
        setAttrIfNotNull(node, "code", code);
        setAttrIfNotNull(node, "message", message);
        setAttrIfNotNull(node, "severity", severity);
        setAttrIfNotNull(node, "set", set);
        setAttrIfNotNull(node, "name", name);
        setAttrIfNotNull(node, "target", target);
        setAttrIfNotNull(node, "collection", collection);
        setAttrIfNotNull(node, "var", var);
        setAttrIfNotNull(node, "index", index);
        setAttrIfNotNull(node, "kind", kind);
        setAttrIfNotNull(node, "key", key);
        setAttrIfNotNull(node, "value", value);
        setAttrIfNotNull(node, "op", op);
        setAttrIfNotNull(node, "min", min);
        setAttrIfNotNull(node, "max", max);
        if (ignoreNull)
            node.setAttr("ignoreNull", true);
        setAttrIfNotNull(node, "keyMissing", keyMissing);
        setAttrIfNotNull(node, "equivalence", equivalence);
        setAttrIfNotNull(node, "comparator", comparator);
        setAttrIfNotNull(node, "direction", direction);
        setAttrIfNotNull(node, "nullPolicy", nullPolicy);
    }

    private void setAttrIfNotNull(XNode node, String name, Object value) {
        if (value != null)
            node.setAttr(name, value);
    }

    private void writeChildArgs(XNode node) {
        if (args == null || args.isEmpty())
            return;
        XNode wrapper = node.makeChild("args");
        for (RefArgsDsl child : args) {
            if (child != null)
                wrapper.appendChild(child.toNode());
        }
    }

    private void writeRuleList(XNode node, String tagName, List<ConstraintRuleDsl> children) {
        if (children == null || children.isEmpty())
            return;
        XNode wrapper = node.makeChild(tagName);
        for (ConstraintRuleDsl child : children) {
            if (child != null)
                wrapper.appendChild(child.toNode());
        }
    }

    public ConstraintRuleDsl cloneInstance() {
        ConstraintRuleDsl copy = new ConstraintRuleDsl();
        copyTo(copy);
        copy.setType(type);
        copy.setId(id);
        copy.setCode(code);
        copy.setMessage(message);
        copy.setSeverity(severity);
        copy.setSet(set);
        copy.setName(name);
        copy.setTarget(target);
        copy.setCollection(collection);
        copy.setVar(var);
        copy.setIndex(index);
        copy.setKind(kind);
        copy.setKey(key);
        copy.setValue(value);
        copy.setOp(op);
        copy.setMin(min);
        copy.setMax(max);
        copy.setIgnoreNull(ignoreNull);
        copy.setKeyMissing(keyMissing);
        copy.setEquivalence(equivalence);
        copy.setComparator(comparator);
        copy.setDirection(direction);
        copy.setNullPolicy(nullPolicy);
        copy.setWhen(when == null ? null : when.cloneInstance());
        copy.setExpr(expr == null ? null : expr.cloneInstance());
        copy.setFilter(filter);
        copy.setArgs(cloneArgs(args));
        copy.setCheck(check == null ? null : check.cloneInstance());
        copy.setAllOf(cloneRules(allOf));
        copy.setAnyOf(cloneRules(anyOf));
        copy.setExactlyOne(cloneRules(exactlyOne));
        copy.setNot(not == null ? null : not.cloneInstance());
        copy.setCases(cloneRules(cases));
        copy.setCase(caseRule == null ? null : caseRule.cloneInstance());
        copy.setElse(elseRule == null ? null : elseRule.cloneInstance());
        copy.setLet(let == null ? null : let.cloneInstance());
        copy.setRef(ref == null ? null : ref.cloneInstance());
        copy.setFocus(focus == null ? null : focus.cloneInstance());
        copy.setForEach(forEach == null ? null : forEach.cloneInstance());
        copy.setCollectionCheck(collectionCheck == null ? null : collectionCheck.cloneInstance());
        return copy;
    }

    private List<RefArgsDsl> cloneArgs(List<RefArgsDsl> list) {
        if (list == null)
            return null;
        List<RefArgsDsl> copy = new ArrayList<>(list.size());
        for (RefArgsDsl item : list) {
            copy.add(item == null ? null : item.cloneInstance());
        }
        return copy;
    }

    private List<ConstraintRuleDsl> cloneRules(List<ConstraintRuleDsl> list) {
        if (list == null)
            return null;
        List<ConstraintRuleDsl> copy = new ArrayList<>(list.size());
        for (ConstraintRuleDsl item : list) {
            copy.add(item == null ? null : item.cloneInstance());
        }
        return copy;
    }

    @Override
    public String toString() {
        return "ConstraintRuleDsl[type=" + type + ", id=" + id + "]";
    }

    static List<String> knownTypes() {
        return Arrays.asList(TYPE_CONSTRAINT, TYPE_CHECK, TYPE_ALL_OF, TYPE_ANY_OF, TYPE_EXACTLY_ONE,
                TYPE_NOT, TYPE_CASES, TYPE_CASE, TYPE_ELSE, TYPE_LET, TYPE_REF, TYPE_FOCUS,
                TYPE_FOR_EACH, TYPE_COLLECTION_CHECK);
    }
}
