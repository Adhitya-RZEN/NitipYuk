package id.nitipyuk.client.auth;

import java.text.Normalizer;
import java.util.Locale;
import java.time.Year;

/** Client feedback for the server's input rules. The server remains authoritative. */
public final class AuthInput {
    private AuthInput() { }

    public static String username(String input) {
        if (input.length() > 256) {
            throw new IllegalArgumentException("Username terlalu panjang.");
        }
        String normalized = Normalizer.normalize(input.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        int length = normalized.codePointCount(0, normalized.length());
        if (length < 3 || length > 32 || !normalized.codePoints().allMatch(codePoint ->
                Character.isLetterOrDigit(codePoint) || codePoint == '.' || codePoint == '_' || codePoint == '-')) {
            throw new IllegalArgumentException("Gunakan 3–32 huruf, angka, titik, garis bawah, atau tanda hubung.");
        }
        return normalized;
    }

    public static String displayName(String input) {
        if (input.length() > 320) {
            throw new IllegalArgumentException("Nama tampilan terlalu panjang.");
        }
        String normalized = Normalizer.normalize(input.strip(), Normalizer.Form.NFKC);
        int length = normalized.codePointCount(0, normalized.length());
        if (length < 1 || length > 80 || normalized.codePoints().anyMatch(
                codePoint -> Character.isISOControl(codePoint) || isSurrogate(codePoint))) {
            throw new IllegalArgumentException("Masukkan nama tampilan yang valid, maksimal 80 karakter.");
        }
        return normalized;
    }

    public static void validatePassword(String password) {
        if (password.isEmpty() || password.length() > 1024 || password.codePoints().anyMatch(AuthInput::isSurrogate)) {
            throw new IllegalArgumentException("Masukkan password yang valid, maksimal 1024 karakter.");
        }
    }

    public static String optionalProfileText(String input, int maxCodePoints, String fieldName, boolean multiline) {
        if (input.length() > 1_024) {
            throw new IllegalArgumentException(fieldName + " terlalu panjang.");
        }
        String normalized = Normalizer.normalize(input.replace("\r\n", "\n").replace('\r', '\n').strip(),
                Normalizer.Form.NFKC);
        if (normalized.isBlank()) {
            return null;
        }
        int length = normalized.codePointCount(0, normalized.length());
        if (length > maxCodePoints || normalized.codePoints().anyMatch(codePoint ->
                isSurrogate(codePoint) || Character.isISOControl(codePoint)
                        && !(multiline && codePoint == '\n'))) {
            throw new IllegalArgumentException(fieldName + " maksimal " + maxCodePoints + " karakter.");
        }
        return normalized;
    }

    public static Integer entryYear(String input) {
        String value = input.strip();
        if (value.isEmpty()) {
            return null;
        }
        if (!value.matches("[0-9]{4}")) {
            throw new IllegalArgumentException("Tahun masuk harus empat angka.");
        }
        int year = Integer.parseInt(value);
        if (year < 1900 || year > Year.now().getValue() + 1) {
            throw new IllegalArgumentException("Masukkan tahun masuk yang valid.");
        }
        return year;
    }

    private static boolean isSurrogate(int codePoint) {
        return codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
    }
}
