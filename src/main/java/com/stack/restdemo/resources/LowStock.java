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
public class LowStock {

    private static final Logger LOG = Logger.getLogger(LowStock.class.getName());

    static final String TO = "swatson1000000@gmail.com";

    @Resource(lookup = "mail/restdemo")
    private Session session;

    record LowStockMessage(String subject, String body) {}

    static LowStockMessage buildMessage(String itemName, long itemId, int newQuantity,
                                        int threshold, String triggeredBy, Instant at) {
        String subject = "Low stock: " + itemName + " (#" + itemId + ") - "
                + newQuantity + " remaining (threshold " + threshold + ")";
        String body = "Item:         " + itemName + '\n'
                + "Item ID:      " + itemId + '\n'
                + "Quantity:     " + newQuantity + '\n'
                + "Threshold:    " + threshold + '\n'
                + "Triggered by: " + triggeredBy + '\n'
                + "At:           " + at + '\n'
                + '\n'
                + "This item has crossed its reorder-at threshold. Consider replenishing.\n";
        return new LowStockMessage(subject, body);
    }

    @Asynchronous
    public void sendLowStockEmail(String itemName, long itemId, int newQuantity,
                                  int threshold, String triggeredBy, Instant at) {
        try {
            Properties p = session.getProperties();
            String user = p.getProperty("mail.user", p.getProperty("mail.from"));
            String password = p.getProperty("mail.password");

            LowStockMessage composed = buildMessage(itemName, itemId, newQuantity,
                    threshold, triggeredBy, at);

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
            LOG.log(Level.INFO, "Low-stock email sent for item {0} (#{1}) to {2}",
                    new Object[]{itemName, itemId, TO});
        } catch (MessagingException e) {
            LOG.log(Level.WARNING, "Low-stock email failed for item " + itemName
                    + " (#" + itemId + "): " + e.getMessage(), e);
        }
    }
}
