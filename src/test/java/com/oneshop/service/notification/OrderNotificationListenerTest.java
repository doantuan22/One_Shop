package com.oneshop.service.notification;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.User;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The after-commit notification listener with a real Spring transaction manager (no database, SMTP mocked). */
@SpringJUnitConfig(OrderNotificationListenerTest.Config.class)
@TestPropertySource(properties = {
        "spring.mail.host=smtp.test",
        "oneshop.mail.from=no-reply@test"})
class OrderNotificationListenerTest {

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new NoopTransactionManager();
        }

        @Bean
        JavaMailSender javaMailSender() {
            return mock(JavaMailSender.class);
        }

        @Bean
        NotificationMailSender notificationMailSender(ObjectProvider<JavaMailSender> mailSender,
                                                      @Value("${spring.mail.host:}") String host,
                                                      @Value("${oneshop.mail.from:}") String from) {
            return new NotificationMailSender(mailSender, host, from);
        }

        @Bean
        OrderNotificationListener orderNotificationListener(NotificationMailSender mailSender) {
            return new OrderNotificationListener(mailSender);
        }

        @Bean
        OrderNotificationPublisher orderNotificationPublisher(ApplicationEventPublisher events,
                                                               @Value("${oneshop.notification.enabled:true}") boolean enabled) {
            return new OrderNotificationPublisher(events, enabled);
        }
    }

    @Autowired JavaMailSender javaMailSender;
    @Autowired NotificationMailSender mailSender;
    @Autowired OrderNotificationListener listener;
    @Autowired OrderNotificationPublisher publisher;
    @Autowired PlatformTransactionManager transactionManager;

    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        reset(javaMailSender);
        tx = new TransactionTemplate(transactionManager);
        when(javaMailSender.createMimeMessage())
                .thenAnswer(invocation -> new MimeMessage(Session.getInstance(new Properties())));
    }

    private static Order order(long id, String email, String name) {
        User user = new User();
        user.setEmail(email);
        user.setFullName(name);
        Order order = new Order();
        ReflectionTestUtils.setField(order, "id", id);
        order.setUser(user);
        order.setPaymentMethod(PaymentMethod.COD);
        order.setFulfillmentType(FulfillmentType.DELIVERY);
        order.setOrderStatus(OrderStatus.CONFIRMED);
        order.setPaymentStatus(OrderPaymentStatus.UNPAID);
        return order;
    }

    @Test
    void sendsOnlyAfterCommit() {
        Order order = order(42L, "khach@example.com", "Khách Hàng");

        tx.executeWithoutResult(status -> {
            publisher.publishOrderStatus(order, OrderStatus.PROCESSING);
            verify(javaMailSender, never()).send(any(MimeMessage.class));
        });

        verify(javaMailSender).send(any(MimeMessage.class));
    }

    @Test
    void sendsNothingOnRollback() {
        Order order = order(43L, "khach@example.com", "Khách Hàng");

        tx.executeWithoutResult(status -> {
            publisher.publishOrderStatus(order, OrderStatus.CANCELLED);
            status.setRollbackOnly();
        });

        verifyNoInteractions(javaMailSender);
    }

    @Test
    void noOpWhenMailUnconfigured() {
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        JavaMailSender smtp = mock(JavaMailSender.class);
        when(provider.getIfAvailable()).thenReturn(smtp);
        NotificationMailSender unconfigured = new NotificationMailSender(provider, "", "");
        OrderNotificationEvent event = new OrderNotificationEvent(44L, "khach@example.com", "Khách Hàng",
                "CONFIRMED", OrderNotificationEvent.Kind.ORDER_STATUS, "Đơn hàng #44 đã được xác nhận.");

        assertThat(unconfigured.isConfigured()).isFalse();
        assertThat(unconfigured.send(event)).isFalse();
        new OrderNotificationListener(unconfigured).onOrderNotification(event);
        verifyNoInteractions(smtp);
    }

    @Test
    void smtpErrorIsSwallowed() {
        doThrow(new MailSendException("SMTP down")).when(javaMailSender).send(any(MimeMessage.class));
        Order order = order(45L, "khach@example.com", "Khách Hàng");

        tx.executeWithoutResult(status -> publisher.publishOrderStatus(order, OrderStatus.COMPLETED));

        verify(javaMailSender).send(any(MimeMessage.class));
    }

    @Test
    void disabledNotificationPublishesNothing() {
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        OrderNotificationPublisher disabled = new OrderNotificationPublisher(events, false);

        disabled.publishOrderStatus(order(46L, "khach@example.com", "Khách Hàng"), OrderStatus.CONFIRMED);

        verifyNoInteractions(events);
    }

    @Test
    void sameStatusIsPublishedOncePerTransaction() {
        Order order = order(47L, "khach@example.com", "Khách Hàng");

        tx.executeWithoutResult(status -> {
            publisher.publishOrderStatus(order, OrderStatus.SHIPPING);
            publisher.publishFulfillmentStatus(order, OrderFulfillmentStatus.SHIPPING);
        });

        verify(javaMailSender, times(1)).send(any(MimeMessage.class));
    }

    @Test
    void fulfillmentMilestoneTextIsDistinctlyPartial() {
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        OrderNotificationPublisher direct = new OrderNotificationPublisher(events, true);
        Order order = order(48L, "khach@example.com", "Khách Hàng");

        direct.publishFulfillmentStatus(order, OrderFulfillmentStatus.SHIPPING);
        direct.publishFulfillmentStatus(order, OrderFulfillmentStatus.COMPLETED);
        direct.publishFulfillmentStatus(order, OrderFulfillmentStatus.READY_FOR_PICKUP);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(3)).publishEvent(captor.capture());
        List<OrderNotificationEvent> sent = captor.getAllValues().stream()
                .map(OrderNotificationEvent.class::cast).toList();
        assertThat(sent).extracting(OrderNotificationEvent::kind)
                .containsOnly(OrderNotificationEvent.Kind.FULFILLMENT);
        assertThat(sent).extracting(OrderNotificationEvent::text).containsExactly(
                "Một phần đơn hàng #48 đang được giao đến quý khách.",
                "Một phần đơn hàng #48 đã hoàn thành.",
                "Một phần đơn hàng #48 sẵn sàng để nhận tại cửa hàng.");
    }

    static final class NoopTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { }
        @Override protected void doRollback(DefaultTransactionStatus status) { }
    }
}
