package io.github.rey5137.topolith.spring.test;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Wrapper;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;
import javax.sql.DataSource;

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.TargetSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.util.ClassUtils;

final class OwnershipDataSource implements DataSource {
    private final DataSource delegate;
    private final String beanName;
    private final DataOwnership listener;

    OwnershipDataSource(DataSource delegate, String beanName, DataOwnership listener) {
        this.delegate = delegate;
        this.beanName = beanName;
        this.listener = listener;
    }

    static DataSource instrument(DataSource source, Class<?> type, String name, DataOwnership listener) {
        if (source instanceof OwnershipDataSource wrapped) source = wrapped.delegate;
        var wrapper = new OwnershipDataSource(source, name, listener);
        if (!canSubclass(type)) {
            return wrapper;
        }
        var proxy = proxyFactory(type, wrapper::wrap);
        // AOT generated the subclass of the declared type, so the target must not narrow it to the runtime class.
        proxy.setTargetSource(new DeclaredTarget(type, source));
        return (DataSource) proxy.getProxy(type.getClassLoader());
    }

    private record DeclaredTarget(Class<?> type, DataSource target) implements TargetSource {
        @Override public Class<?> getTargetClass() { return type; }
        @Override public boolean isStatic() { return true; }
        @Override public Object getTarget() { return target; }
        @Override public void releaseTarget(Object target) { }
    }

    static Class<?> proxyType(Class<?> type) {
        return canSubclass(type) ? proxyFactory(type, UnaryOperator.identity())
                .getProxyClass(type.getClassLoader()) : type;
    }

    private static boolean canSubclass(Class<?> type) {
        return !type.isInterface() && !Modifier.isFinal(type.getModifiers()) && !Proxy.isProxyClass(type);
    }

    private static ProxyFactory proxyFactory(Class<?> type, UnaryOperator<Connection> wrap) {
        var proxy = new ProxyFactory();
        proxy.setTargetClass(type);
        proxy.setInterfaces(ClassUtils.getAllInterfacesForClass(type));
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new ConnectionAdvice(wrap));
        return proxy;
    }

    // Spring keys generated subclasses on the advice type as well as the pool type.
    private record ConnectionAdvice(UnaryOperator<Connection> wrap) implements MethodInterceptor {
        @Override public Object invoke(MethodInvocation invocation) throws Throwable {
            Object result = invocation.proceed();
            if (invocation.getMethod().getName().equals("getConnection") && result instanceof Connection connection) {
                return wrap.apply(connection);
            }
            return result;
        }
    }

    DataSource delegate() { return delegate; }

    @Override public Connection getConnection() throws SQLException {
        return wrap(delegate.getConnection());
    }

    @Override public Connection getConnection(String username, String password) throws SQLException {
        return wrap(delegate.getConnection(username, password));
    }

    private Connection wrap(Connection connection) {
        if (Proxy.isProxyClass(connection.getClass())
                && Proxy.getInvocationHandler(connection) instanceof CheckedConnection checked) {
            connection = checked.connection;
        }
        return proxy(Connection.class, new CheckedConnection(connection));
    }

    private final class CheckedConnection implements InvocationHandler {
        private final Connection connection;

        CheckedConnection(Connection connection) {
            this.connection = connection;
        }

        @Override public Object invoke(Object self, Method method, Object[] args) throws Throwable {
            Object result = OwnershipDataSource.invoke(self, connection, method, args);
            if (result instanceof Statement statement && Statement.class.isAssignableFrom(method.getReturnType())) {
                // A connection proxy over another bean's wrapper returns that bean's check; only this bean's applies.
                if (Proxy.isProxyClass(statement.getClass())
                        && Proxy.getInvocationHandler(statement) instanceof CheckedStatement inner) {
                    statement = inner.statement;
                }
                String sql = args != null && args.length > 0 && args[0] instanceof String text ? text : null;
                return proxy(method.getReturnType(), new CheckedStatement(connection, (Connection) self, statement,
                        sql));
            }
            if (result instanceof DatabaseMetaData metadata && method.getName().equals("getMetaData")) {
                return proxy(DatabaseMetaData.class, (view, operation, values) -> operation.getName()
                        .equals("getConnection") ? self : OwnershipDataSource.invoke(view, metadata, operation,
                                values));
            }
            return result;
        }
    }

    private final class CheckedStatement implements InvocationHandler {
        private final Connection connection;
        private final Connection wrapped;
        private final Statement statement;
        private final String prepared;
        private final List<String> batch = new ArrayList<>();

        CheckedStatement(Connection connection, Connection wrapped, Statement statement, String prepared) {
            this.connection = connection;
            this.wrapped = wrapped;
            this.statement = statement;
            this.prepared = prepared;
        }

        @Override public Object invoke(Object self, Method method, Object[] args) throws Throwable {
            String methodName = method.getName();
            switch (methodName) {
                case "getConnection" -> { return wrapped; }
                case "execute", "executeQuery", "executeUpdate", "executeLargeUpdate" -> {
                    String sql = sql(args);
                    if (sql != null) listener.check(beanName, connection, List.of(sql));
                }
                case "executeBatch", "executeLargeBatch" -> {
                    return executeBatch(self, method, args);
                }
                default -> { }
            }
            Object result = OwnershipDataSource.invoke(self, statement, method, args);
            if (methodName.equals("addBatch")) batch.add(sql(args));
            else if (methodName.equals("clearBatch") || methodName.equals("close")) batch.clear();
            if (result instanceof ResultSet rows) {
                return proxy(ResultSet.class, (view, operation, values) -> operation.getName().equals("getStatement")
                        ? self : OwnershipDataSource.invoke(view, rows, operation, values));
            }
            return result;
        }

        private String sql(Object[] args) {
            return args == null || args.length == 0 ? prepared : (String) args[0];
        }

        private Object executeBatch(Object self, Method method, Object[] args) throws Throwable {
            try {
                listener.check(beanName, connection, batch);
                Object result = OwnershipDataSource.invoke(self, statement, method, args);
                batch.clear();
                return result;
            } catch (Throwable failure) {
                try {
                    statement.clearBatch();
                    batch.clear();
                } catch (SQLException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(OwnershipDataSource.class.getClassLoader(),
                new Class<?>[]{type}, handler));
    }

    private static Object invoke(Object self, Wrapper delegate, Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "unwrap" -> { if (((Class<?>) args[0]).isInstance(self)) return self; }
            case "isWrapperFor" -> { if (((Class<?>) args[0]).isInstance(self)) return true; }
            case "equals" -> { return self == args[0]; }
            case "hashCode" -> { return System.identityHashCode(self); }
            default -> { }
        }
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    @Override public <T> T unwrap(Class<T> type) throws SQLException {
        if (type.isInstance(this)) return type.cast(this);
        if (type.isInstance(delegate)) return type.cast(delegate);
        return delegate.unwrap(type);
    }

    @Override public boolean isWrapperFor(Class<?> type) throws SQLException {
        return type.isInstance(this) || type.isInstance(delegate) || delegate.isWrapperFor(type);
    }

    @Override public PrintWriter getLogWriter() throws SQLException { return delegate.getLogWriter(); }
    @Override public void setLogWriter(PrintWriter out) throws SQLException { delegate.setLogWriter(out); }
    @Override public void setLoginTimeout(int seconds) throws SQLException { delegate.setLoginTimeout(seconds); }
    @Override public int getLoginTimeout() throws SQLException { return delegate.getLoginTimeout(); }
    @Override public Logger getParentLogger() throws java.sql.SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }
}
