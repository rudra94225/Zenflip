package com.zenflip.focus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Local identity & strict username validation utilities (100% pure Java, JVM-testable).
 * - Uses domain-salted SHA-256 strictly on-device to derive a default ZF-XXXXXX Profile ID.
 * - Cloud records are keyed by Firebase Auth UID (never by an email hash).
 * - Normalizes usernames into canonical Firebase-safe keys (`^[a-z0-9]{3,24}$`) so lookalikes
 *   (e.g., "Aarav_M" vs "aaravm" vs "Aarav.M") cannot spoof existing users or bots.
 * - Blocks email addresses from being used as public usernames.
 */
public final class AccountIdentity {

    private static final String ID_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String LOCAL_ID_SALT = "zenflip-local-profile-v2::";
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9+_.-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+$"
    );
    private static final Pattern ALLOWED_USERNAME_CHARS = Pattern.compile("^[A-Za-z0-9._\\- ]{3,24}$");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private AccountIdentity() {
    }

    public static String normalizeEmail(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.US);
    }

    public static boolean isValidEmail(String raw) {
        String norm = normalizeEmail(raw);
        return !norm.isEmpty()
                && norm.length() <= 128
                && !norm.contains("..")
                && EMAIL_PATTERN.matcher(norm).matches();
    }

    public static String cleanDisplayUsername(String raw) {
        if (raw == null) return "";
        String s = MULTI_SPACE.matcher(raw.trim()).replaceAll(" ");
        if (s.length() > 24) s = s.substring(0, 24).trim();
        return s;
    }

    /**
     * Canonical lowercase alphanumeric uniqueness key (`^[a-z0-9]{3,24}$`).
     * Safe for Firebase RTDB keys (never contains `.`, `$`, `#`, `[`, `]`, `/`)
     * and blocks punctuation/case spoofing of existing users or bots.
     */
    public static String normalizeUsernameKey(String rawDisplayName) {
        String clean = cleanDisplayUsername(rawDisplayName).toLowerCase(Locale.US);
        String key = clean.replaceAll("[^a-z0-9]", "");
        if (key.length() > 24) key = key.substring(0, 24);
        return key;
    }

    /**
     * Validates a public username locally (format, length, no emails, no reserved bot names).
     * Returns null if valid, or a user-facing error message if invalid.
     */
    public static String validateUsernameLocally(String rawDisplayName) {
        String clean = cleanDisplayUsername(rawDisplayName);
        if (clean.isEmpty()) {
            return "Please enter a username.";
        }
        if (clean.contains("@") || EMAIL_PATTERN.matcher(clean).matches()) {
            return "Do not use an email address as your public username.";
        }
        if (clean.length() < 3 || clean.length() > 24) {
            return "Username must be between 3 and 24 characters.";
        }
        if (!ALLOWED_USERNAME_CHARS.matcher(clean).matches()) {
            return "Username can only contain letters, numbers, spaces, '.', '_' or '-'.";
        }
        String key = normalizeUsernameKey(clean);
        if (key.length() < 3) {
            return "Username must include at least 3 letters or numbers.";
        }
        if (BotChallengerEngine.isReservedBotUsername(clean)) {
            return "This username is already taken. Please choose a different username.";
        }
        return null;
    }

    /**
     * Masks an email address for local private display to the user themselves.
     */
    public static String maskEmailForPrivateDisplay(String rawEmail) {
        String norm = normalizeEmail(rawEmail);
        int at = norm.indexOf('@');
        if (at <= 1) return norm;
        String local = norm.substring(0, at);
        String domain = norm.substring(at);
        int keep = Math.min(2, local.length());
        return local.substring(0, keep) + "***" + domain;
    }

    /**
     * Local-only domain-salted identifier derived from normalized email.
     * NEVER published to Firebase RTDB or shared with other users.
     */
    public static String deriveAccountKey(String email) {
        String norm = normalizeEmail(email);
        if (norm.isEmpty()) return "";
        byte[] digest = sha256(LOCAL_ID_SALT + norm);
        StringBuilder hex = new StringBuilder(24);
        for (int i = 0; i < 12 && i < digest.length; i++) {
            int b = digest[i] & 0xFF;
            if (b < 16) hex.append('0');
            hex.append(Integer.toHexString(b));
        }
        return hex.toString();
    }

    /**
     * Derives a deterministic default Profile ID ("ZF-" + 6 uppercase alphanumeric chars)
     * from a domain-salted SHA-256 hash of the normalized email.
     */
    public static String deriveDefaultProfileId(String email) {
        String norm = normalizeEmail(email);
        if (norm.isEmpty()) return "ZF-000000";
        byte[] digest = sha256(LOCAL_ID_SALT + norm);
        StringBuilder sb = new StringBuilder("ZF-");
        for (int i = 0; i < 6; i++) {
            int idx = (digest[12 + i] & 0xFF) % ID_ALPHABET.length();
            sb.append(ID_ALPHABET.charAt(idx));
        }
        return sb.toString();
    }

    private static byte[] sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            byte[] fallback = new byte[32];
            byte[] src = input.getBytes(StandardCharsets.UTF_8);
            int h = 0x811C9DC5;
            for (int i = 0; i < 32; i++) {
                h ^= (src.length > 0 ? src[i % src.length] : i);
                h *= 0x01000193;
                fallback[i] = (byte) ((h >>> 16) ^ (h & 0xFF));
            }
            return fallback;
        }
    }
}
