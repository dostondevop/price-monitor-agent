package uz.pricemonitor.support;

import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/** Stack traces can contain request URLs, so they are masked too. */
public class MaskingThrowableConverter extends ExtendedThrowableProxyConverter {
    @Override
    public String convert(ILoggingEvent event) {
        return MaskingConverter.mask(super.convert(event));
    }
}
