package demo.core;

import java.lang.reflect.Method;
import java.math.BigDecimal;

/** Deliberate reflection use to demonstrate keepMembers. */
public final class QuoteFormatter {
    public String format(BigDecimal total) throws ReflectiveOperationException {
        Method method = QuoteFormatter.class.getDeclaredMethod("render", BigDecimal.class);
        method.setAccessible(true);
        return (String) method.invoke(this, total);
    }

    private String render(BigDecimal total) {
        return "CNY " + total.toPlainString();
    }
}
