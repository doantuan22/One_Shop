package com.oneshop.service.notification;

import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Sends order notification e-mails through the same SMTP configuration as {@code OtpMailSender}. When mail is not
 * configured the send is a no-op; a configured SMTP failure is reported to the caller so the after-commit listener
 * can swallow it.
 */
@Component
public class NotificationMailSender {

    private final ObjectProvider<JavaMailSender> mailSender;
    private final String host;
    private final String from;

    public NotificationMailSender(ObjectProvider<JavaMailSender> mailSender,
                                  @Value("${spring.mail.host:}") String host,
                                  @Value("${oneshop.mail.from:}") String from) {
        this.mailSender = mailSender;
        this.host = host;
        this.from = from;
    }

    public boolean isConfigured() {
        return host != null && !host.isBlank() && from != null && !from.isBlank() && mailSender.getIfAvailable() != null;
    }

    /** Returns {@code true} when a message was handed to SMTP; a no-op (unconfigured mail, blank recipient) is {@code false}. */
    public boolean send(OrderNotificationEvent event) {
        if (!isConfigured() || event == null || event.recipientEmail() == null || event.recipientEmail().isBlank()) {
            return false;
        }
        JavaMailSender sender = mailSender.getIfAvailable();
        if (sender == null) {
            return false;
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(from, "OneShop");
            helper.setTo(event.recipientEmail().trim());
            helper.setSubject(subject(event));
            helper.setText(body(event));
            sender.send(message);
            return true;
        } catch (Exception ex) {
            throw new NotificationMailException("Không gửi được email thông báo.", ex);
        }
    }

    private static String subject(OrderNotificationEvent event) {
        return "Cập nhật đơn hàng #" + event.orderId() + " - OneShop";
    }

    private static String body(OrderNotificationEvent event) {
        String name = event.customerName() == null || event.customerName().isBlank()
                ? "bạn" : event.customerName().trim();
        String text = event.text() == null || event.text().isBlank()
                ? "Đơn hàng #" + event.orderId() + " đã được cập nhật." : event.text().trim();
        return "Xin chào " + name + ",\n\n" + text + "\n\nOneShop";
    }

    public static class NotificationMailException extends RuntimeException {
        public NotificationMailException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
