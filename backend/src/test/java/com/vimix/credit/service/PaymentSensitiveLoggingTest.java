package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.vimix.common.web.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PaymentSensitiveLoggingTest {
    @Test
    void malformedRequestDoesNotLogExceptionMessageOrRequestFragment() {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> records = new ListAppender<>();
        records.start();
        logger.addAppender(records);
        try {
            new GlobalExceptionHandler().malformed(new IllegalArgumentException("secret=merchant-test-secret"));
            assertEquals(1, records.list.size());
            ILoggingEvent event = records.list.getFirst();
            assertFalse(event.getFormattedMessage().contains("merchant-test-secret"));
            assertNull(event.getThrowableProxy());
        } finally {
            logger.detachAppender(records);
            records.stop();
        }
    }
}
