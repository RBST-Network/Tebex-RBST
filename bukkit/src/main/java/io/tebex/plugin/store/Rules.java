package io.tebex.plugin.store;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;

final class Rules {
    static final String PAID = "Complete", MANUAL = "Complimentary";
    static final Pattern ID = Pattern.compile("[A-Za-z0-9_.:-]{1,100}");
    static String uuid(String raw) {
        if (raw == null) return "";
        String s = raw.replaceFirst("^([a-fA-F0-9]{8})([a-fA-F0-9]{4})([a-fA-F0-9]{4})([a-fA-F0-9]{4})([a-fA-F0-9]{12})$", "$1-$2-$3-$4-$5");
        try {
            String id = UUID.fromString(s).toString();
            return id.equalsIgnoreCase(s) && !id.matches("[0-]+") ? id : "";
        } catch (IllegalArgumentException ex) { return ""; }
    }
    static String key(String input) {
        return UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8)).toString();
    }
    static String status(String id) {
        switch (id.toLowerCase(Locale.ROOT)) {
            case "1": case "completed": case "complete": return PAID;
            case "2": case "refund": case "refunded": return "Refunded";
            case "3": case "chargeback": return "Chargeback";
            case "18": case "declined": return "Declined";
            case "19": case "pending": return "Pending";
            case "21": return "Refund pending";
            case "disputed": return "Disputed";
            default: return "Review";
        }
    }
    static String text(String s) {
        return s.replaceAll("[\\p{Cc}\\p{Cf}§]", "").trim();
    }
    static long date(String v) {
        try {
            if (v.matches("[0-9]{10}")) return Long.parseLong(v)*1000L;
            if (v.matches("[0-9]{13}")) return Long.parseLong(v);
            return Instant.parse(v.replace(" ", "T").replaceFirst("(T\\d\\d:\\d\\d:\\d\\d)$", "$1Z")).toEpochMilli();
        } catch (Exception ex) { return 0; }
    }
    static String category(String title) {
        String s = title.toLowerCase(Locale.ROOT);
        if (s.contains("bundle") || s.contains("pack ")) return "Bundles";
        if (s.contains("key") || s.contains("crate")) return "Keys";
        if (s.contains("ember")) return "Embers";
        if (s.contains("tag")) return "Tags";
        if (s.matches(".*(rank|upgrade|divine|elite|celestial|champion|unreal|rbst\\+).*")) return "Ranks";
        if (s.matches(".*(color|cosmetic|pet|particle).*")) return "Cosmetics";
        return "Other";
    }
    static String legacy(String name) {
        switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "rbst++": return "Divine";
            case "rbst+": return "Celestial";
            case "unreal+": return "Elite";
            case "unreal": return "Champion";
            case "custom tag": return "Custom Tag Slot";
            default: return "";
        }
    }
    static void total(Map<String,BigDecimal> sums, String state, String unit, String amount) {
        if (!PAID.equals(state) || !unit.matches("[A-Z]{3}") || !amount.matches("[0-9]{1,12}(\\.[0-9]{1,8})?")) return;
        sums.merge(unit, new BigDecimal(amount), BigDecimal::add);
    }
    static boolean signed(String secret, byte[] bytes, String signature) throws Exception {
        if (secret.isEmpty() || signature == null || !signature.matches("[0-9a-fA-F]{64}")) return false;
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b:hash) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] expected = mac.doFinal(hex.toString().getBytes(StandardCharsets.US_ASCII));
        byte[] supplied = new byte[32];
        for (int i=0;i<32;i++) supplied[i]=(byte)Integer.parseInt(signature.substring(i*2,i*2+2),16);
        return MessageDigest.isEqual(expected,supplied);
    }
}
