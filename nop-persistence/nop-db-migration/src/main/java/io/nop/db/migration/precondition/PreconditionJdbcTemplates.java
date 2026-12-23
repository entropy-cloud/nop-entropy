package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_OPERATION_NOT_ALLOWED;

/**
 * Default-deny read-only facade of {@link IJdbcTemplate} for {@code customCondition} XPL.
 *
 * <p>Only the query/metadata surface is reachable: {@code executeQuery}, the
 * {@code exists*} probes, {@code getTableMeta} and {@code getDialectForQuerySpace}.
 * Everything else - updates, DDL, transaction control, raw connections - is a typed
 * error. The facade is what makes evaluating a precondition outside the unit
 * transaction safe: the expression keeps reading access but no write or connection
 * escape.</p>
 */
public final class PreconditionJdbcTemplates {

    private static final Set<String> ALLOWED_METHODS = Set.of(
            "executeQuery", "getTableMeta", "getDialectForQuerySpace");

    private PreconditionJdbcTemplates() {
    }

    /**
     * The read-only facade of the command's template, or {@code null} when the command
     * has none (the XPL then sees null, exactly like the underlying context).
     */
    public static IJdbcTemplate readOnly(IJdbcTemplate delegate) {
        if (delegate == null) {
            return null;
        }
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, new ReadOnlyHandler(delegate));
    }

    static boolean isAllowed(String methodName) {
        return ALLOWED_METHODS.contains(methodName) || methodName.startsWith("exists");
    }

    private static final class ReadOnlyHandler implements InvocationHandler {
        private final IJdbcTemplate delegate;

        private ReadOnlyHandler(IJdbcTemplate delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                switch (method.getName()) {
                    case "equals":
                        return proxy == args[0];
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "toString":
                        return "PreconditionJdbcTemplate[read-only]";
                    default:
                        return null;
                }
            }
            if (!isAllowed(method.getName())) {
                throw new NopException(ERR_DB_MIGRATION_PRECONDITION_OPERATION_NOT_ALLOWED)
                        .param(ARG_ACTION, method.getName());
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("cannot invoke the read-only facade method "
                        + method.getName(), e);
            }
        }
    }
}
