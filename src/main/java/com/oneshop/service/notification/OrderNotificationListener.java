package com.oneshop.service.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends the notification only after the transaction that published it has committed; a rollback sends nothing. The
 * send is best-effort: any failure is logged and swallowed, so it never reaches the caller or breaks the committed
 * operation.
 */
@Component
public class OrderNotificationListener {

    private static final Logger log = LoggerFactory.getLogger(OrderNotificationListener.class);

    private final NotificationMailSender mailSender;

    public OrderNotificationListener(NotificationMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderNotification(OrderNotificationEvent event) {
        try {
            mailSender.send(event);
        } catch (Throwable ex) {
            log.warn("Order notification{} could not be sent: {}",
                    event == null ? "" : " for order #" + event.orderId(), ex.getMessage());
        }
    }
}
