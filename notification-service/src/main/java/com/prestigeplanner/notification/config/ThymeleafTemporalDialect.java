package com.prestigeplanner.notification.config;

import org.thymeleaf.context.IExpressionContext;
import org.thymeleaf.dialect.AbstractDialect;
import org.thymeleaf.dialect.IExpressionObjectDialect;
import org.thymeleaf.expression.IExpressionObjectFactory;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.Collections;
import java.util.Set;

/** Small local equivalent of the Java 8 time dialect needed by the existing templates. */
public final class ThymeleafTemporalDialect extends AbstractDialect implements IExpressionObjectDialect {
    private static final Set<String> NAMES = Collections.singleton("temporals");
    private final IExpressionObjectFactory factory = new IExpressionObjectFactory() {
        @Override public Set<String> getAllExpressionObjectNames() { return NAMES; }
        @Override public Object buildObject(IExpressionContext context, String name) {
            return "temporals".equals(name) ? new Temporals() : null;
        }
        @Override public boolean isCacheable(String name) { return true; }
    };

    public ThymeleafTemporalDialect() { super("Prestige Planner Java Time Dialect"); }
    @Override public IExpressionObjectFactory getExpressionObjectFactory() { return factory; }

    public static final class Temporals {
        public String format(TemporalAccessor value, String pattern) {
            if (value == null) return "";
            return DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault()).format(value);
        }
    }
}
