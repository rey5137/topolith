package fixture.parity.support;

import java.lang.reflect.InvocationTargetException;

import org.slf4j.MDC;
import org.springframework.util.ClassUtils;

public final class RequestState {
    public static final ThreadLocal<String> AUTH = new ThreadLocal<>();
    public static final ThreadLocal<String> TENANT = new ThreadLocal<>();

    private RequestState() { }

    public static String current() {
        return AUTH.get() + "|" + MDC.get("user.id") + "|" + MDC.get("private") + "|" + TENANT.get()
                + "|" + transactionActive();
    }

    public static boolean transactionActive() {
        String type = "org.springframework.transaction.support.TransactionSynchronizationManager";
        if (!ClassUtils.isPresent(type, RequestState.class.getClassLoader())) { return false; }
        try {
            return (boolean) Class.forName(type).getMethod("isActualTransactionActive").invoke(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure instanceof InvocationTargetException invocation
                    ? invocation.getCause() : failure);
        }
    }

    public static void set(String auth, String mdc, String privateValue, String tenant) {
        AUTH.set(auth);
        MDC.put("user.id", mdc);
        if (privateValue == null) { MDC.remove("private"); }
        else { MDC.put("private", privateValue); }
        TENANT.set(tenant);
    }

    public static void clear() {
        AUTH.remove();
        TENANT.remove();
        MDC.remove("user.id");
        MDC.remove("private");
    }
}
