package io.nop.devtools.recorder.lineage;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;

/**
 * 泛值与歧义安全护栏（plan 2598 §6.2 Step 3 Anti-Misbinding Guard）。
 */
public final class LineageValueGuard {
    private LineageValueGuard() {
    }

    /** 禁止做血缘替换的入参字段（分页 / 数量 / 金额语义）。 */
    public static final Set<String> FORBIDDEN_CONSUMER_FIELDS = Set.of(
            "pageno", "pagesize", "limit", "offset", "page", "pagecount");

    private static final Set<String> FORBIDDEN_FIELD_PREFIXES = Set.of(
            "amount", "price", "qty", "quantity", "total_", "count");

    /** 生产者值资格：拒 null / boolean / 空串；无 PK/FK 语义的短整型小数字。 */
    public static boolean isEligibleProducerValue(Object value, boolean pkOrFkSemantics) {
        if (value == null || value instanceof Boolean)
            return false;
        if (value instanceof String str) {
            if (str.isEmpty())
                return false;
            // 纯数字字符串按数字规则评估（如 CSV 读回值）
            if (isNumericString(str))
                return pkOrFkSemantics || isLargeEnoughNumber(new BigDecimal(str));
            return true;
        }
        if (value instanceof Number number) {
            return pkOrFkSemantics || isLargeEnoughNumber(toBigDecimal(number));
        }
        return true;
    }

    /** 消费侧字段名是否禁替（分页/金额/数量语义）。 */
    public static boolean isForbiddenConsumerField(String fieldName) {
        if (fieldName == null)
            return false;
        String lower = fieldName.toLowerCase(Locale.ROOT);
        if (FORBIDDEN_CONSUMER_FIELDS.contains(lower))
            return true;
        for (String prefix : FORBIDDEN_FIELD_PREFIXES) {
            if (lower.startsWith(prefix))
                return true;
        }
        return false;
    }

    /** 字段名与生产者来源列/属性名的精确匹配评分（FK 精确匹配优先）。 */
    public static int nameMatchScore(String fieldName, LineageProducer producer) {
        if (fieldName == null)
            return 0;
        if (fieldName.equals(producer.propName()) || fieldName.equals(producer.originCol()))
            return 100;
        String lower = fieldName.toLowerCase(Locale.ROOT);
        String target = producer.propName() == null ? "" : producer.propName().toLowerCase(Locale.ROOT);
        if (!target.isEmpty() && lower.endsWith(target))
            return 80;
        if (producer.propName() != null && lower.endsWith("id")
                && producer.propName().toLowerCase(Locale.ROOT).endsWith("id"))
            return 50;
        return 0;
    }

    /** 数值等价比较（Long/Integer/String 数字跨类型等值）。 */
    public static boolean valuesEqual(Object a, Object b) {
        if (a == null || b == null)
            return false;
        if (a instanceof Number || b instanceof Number
                || (a instanceof String sa && isNumericString(sa))
                || (b instanceof String sb && isNumericString(sb))) {
            BigDecimal ba = toBigDecimalValue(a);
            BigDecimal bb = toBigDecimalValue(b);
            if (ba != null && bb != null)
                return ba.compareTo(bb) == 0;
        }
        return a.equals(b);
    }

    private static boolean isLargeEnoughNumber(BigDecimal value) {
        return value.abs().compareTo(BigDecimal.valueOf(100)) > 0;
    }

    private static boolean isNumericString(String str) {
        try {
            new BigDecimal(str);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static BigDecimal toBigDecimal(Number number) {
        if (number instanceof BigDecimal bd)
            return bd;
        return new BigDecimal(number.toString());
    }

    private static BigDecimal toBigDecimalValue(Object value) {
        try {
            if (value instanceof Number number)
                return toBigDecimal(number);
            if (value instanceof String str && isNumericString(str))
                return new BigDecimal(str);
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }
}
