package com.stack.restdemo.resources;

import java.time.Instant;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

import jakarta.annotation.Resource;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.Stateless;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

@Stateless
public class Shipped {

    private static final Logger LOG = Logger.getLogger(Shipped.class.getName());

    static final String TO = "swatson1000000@gmail.com";

    @Resource(lookup = "mail/restdemo")
    private Session session;

    record ShippedMessage(String subject, String body) {}

    static ShippedMessage buildMessage(String customerName, String itemName, long itemId,
                                       int shippedQuantity, int orderedQuantity,
                                       Long balanceOrderId, Instant shippedAt) {
        int balance = orderedQuantity - shippedQuantity;
        boolean partial = balance > 0;

        String subject = "Order shipped: " + shippedQuantity + " x " + itemName
                + " (#" + itemId + ")";
        if (partial) subject = "Partial " + subject.substring(0, 1).toLowerCase()
                + subject.substring(1);

        StringBuilder body = new StringBuilder()
                .append("Customer:     ").append(customerName).append('\n')
                .append("Item:         ").append(itemName).append('\n')
                .append("Item ID:      ").append(itemId).append('\n')
                .append("Quantity:     ").append(shippedQuantity).append('\n')
                .append("Date shipped: ").append(shippedAt).append('\n');
        if (partial) {
            body.append('\n')
                .append("This is a partial shipment. ")
                .append(balance).append(" ").append(itemName)
                .append(balance == 1 ? " is " : " are ")
                .append("still owed and will be shipped when the item is replenished");
            if (balanceOrderId != null) {
                body.append(" (queued as order #").append(balanceOrderId).append(")");
            }
            body.append(".\n");
        }
        return new ShippedMessage(subject, body.toString());
    }

    @Asynchronous
    public void sendShippedEmail(String customerName, String itemName, long itemId,
                                 int shippedQuantity, int orderedQuantity,
                                 Long balanceOrderId, Instant shippedAt) {
        try {
            Properties p = session.getProperties();
            String user = p.getProperty("mail.user", p.getProperty("mail.from"));
            String password = p.getProperty("mail.password");

            ShippedMessage composed = buildMessage(customerName, itemName, itemId,
                    shippedQuantity, orderedQuantity, balanceOrderId, shippedAt);

            MimeMessage msg = new MimeMessage(session);
            String from = p.getProperty("mail.from", user);
            if (from != null) msg.setFrom(new InternetAddress(from));
            msg.setRecipients(Message.RecipientType.TO, InternetAddress.parse(TO));
            msg.setSubject(composed.subject());
            msg.setText(composed.body());

            try (Transport t = session.getTransport()) {
                if (password != null) {
                    t.connect(user, password);
                } else {
                    t.connect();
                }
                t.sendMessage(msg, msg.getAllRecipients());
            }
            LOG.log(Level.INFO, "Shipped email sent for item {0} (#{1}) to {2}",
                    new Object[]{itemName, itemId, TO});
        } catch (MessagingException e) {
            LOG.log(Level.WARNING, "Shipped email failed for item " + itemName
                    + " (#" + itemId + "): " + e.getMessage(), e);
        }
    }
}
