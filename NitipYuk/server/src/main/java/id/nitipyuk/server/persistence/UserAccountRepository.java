package id.nitipyuk.server.persistence;

import id.nitipyuk.server.security.PasswordHash;
import id.nitipyuk.shared.auth.ProfileUpdate;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** User persistence; callers must compute password hashes before calling create. */
public final class UserAccountRepository {
    private final SqliteDatabase database;
    private final WriteCoordinator writes;

    public UserAccountRepository(SqliteDatabase database, WriteCoordinator writes) {
        this.database = Objects.requireNonNull(database, "database");
        this.writes = Objects.requireNonNull(writes, "writes");
    }

    public UserAccount create(
            UUID id, String username, String displayName, PasswordHash passwordHash, Instant now) throws SQLException {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(passwordHash, "passwordHash");
        Objects.requireNonNull(now, "now");
        String normalizedUsername = normalizeUsername(username);
        String safeDisplayName = normalizeDisplayName(displayName);
        long timestamp = epochMillis(now);

        writes.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO users(id, username_norm, display_name, password_hash, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(username_norm) DO NOTHING
                    """)) {
                statement.setString(1, id.toString());
                statement.setString(2, normalizedUsername);
                statement.setString(3, safeDisplayName);
                statement.setString(4, passwordHash.encoded());
                statement.setLong(5, timestamp);
                statement.setLong(6, timestamp);
                if (statement.executeUpdate() == 0) {
                    throw new UsernameTakenException();
                }
            }
            return null;
        });
        return new UserAccount(id, normalizedUsername, safeDisplayName, Instant.ofEpochMilli(timestamp));
    }

    public Optional<UserAccount> findById(UUID id) throws SQLException {
        Objects.requireNonNull(id, "id");
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        SELECT username_norm, display_name, created_at_ms, university, faculty, department,
                               study_program, entry_year, bio
                        FROM users WHERE id = ?
                        """)) {
            statement.setString(1, id.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                return Optional.of(readAccount(id, result));
            }
        }
    }

    public Optional<PasswordHash> findPasswordHash(String username) throws SQLException {
        return findForLogin(username).map(LoginAccount::passwordHash);
    }

    public Optional<LoginAccount> findForLogin(String username) throws SQLException {
        String normalizedUsername = normalizeUsername(username);
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        SELECT id, username_norm, display_name, created_at_ms, password_hash,
                               university, faculty, department, study_program, entry_year, bio
                        FROM users WHERE username_norm = ?
                        """)) {
            statement.setString(1, normalizedUsername);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                UserAccount account = readAccount(UUID.fromString(result.getString("id")), result);
                return Optional.of(new LoginAccount(account, PasswordHash.fromEncoded(result.getString("password_hash"))));
            }
        }
    }

    public Optional<UserAccount> updateDisplayName(UUID id, String displayName, Instant now) throws SQLException {
        Objects.requireNonNull(id, "id");
        String normalized = normalizeDisplayName(displayName);
        long timestamp = epochMillis(now);
        return writes.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE users SET display_name = ?, updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ?
                        RETURNING username_norm, display_name, created_at_ms, university, faculty, department,
                                  study_program, entry_year, bio
                    """)) {
                statement.setString(1, normalized);
                statement.setLong(2, timestamp);
                statement.setString(3, id.toString());
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? Optional.of(readAccount(id, result)) : Optional.empty();
                }
            }
        });
    }

    public Optional<UserAccount> updateProfile(UUID id, ProfileUpdate profile, Instant now) throws SQLException {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(now, "now");
        String displayName = normalizeDisplayName(profile.displayName());
        long timestamp = epochMillis(now);
        return writes.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE users SET display_name = ?, university = ?, faculty = ?, department = ?,
                        study_program = ?, entry_year = ?, bio = ?, updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ?
                    RETURNING username_norm, display_name, created_at_ms, university, faculty, department,
                              study_program, entry_year, bio
                    """)) {
                statement.setString(1, displayName);
                statement.setString(2, profile.university());
                statement.setString(3, profile.faculty());
                statement.setString(4, profile.department());
                statement.setString(5, profile.studyProgram());
                if (profile.entryYear() == null) {
                    statement.setNull(6, java.sql.Types.INTEGER);
                } else {
                    statement.setInt(6, profile.entryYear());
                }
                statement.setString(7, profile.bio());
                statement.setLong(8, timestamp);
                statement.setString(9, id.toString());
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? Optional.of(readAccount(id, result)) : Optional.empty();
                }
            }
        });
    }

    private static UserAccount readAccount(UUID id, ResultSet result) throws SQLException {
        int year = result.getInt("entry_year");
        Integer entryYear = result.wasNull() ? null : year;
        return new UserAccount(id, result.getString("username_norm"), result.getString("display_name"),
                Instant.ofEpochMilli(result.getLong("created_at_ms")), result.getString("university"),
                result.getString("faculty"), result.getString("department"), result.getString("study_program"),
                entryYear, result.getString("bio"));
    }

    public static String normalizeUsername(String username) {
        Objects.requireNonNull(username, "username");
        String normalized = Normalizer.normalize(username.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        int codePoints = normalized.codePointCount(0, normalized.length());
        if (codePoints < 3 || codePoints > 32) {
            throw new IllegalArgumentException("Username must be 3 to 32 characters");
        }
        boolean valid = normalized.codePoints().allMatch(codePoint -> Character.isLetterOrDigit(codePoint)
                || codePoint == '.' || codePoint == '_' || codePoint == '-');
        if (!valid) {
            throw new IllegalArgumentException("Username contains unsupported characters");
        }
        return normalized;
    }

    public static String normalizeDisplayName(String displayName) {
        Objects.requireNonNull(displayName, "displayName");
        String normalized = Normalizer.normalize(displayName.strip(), Normalizer.Form.NFKC);
        int codePoints = normalized.codePointCount(0, normalized.length());
        if (normalized.isBlank() || codePoints > 80 || normalized.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Display name is outside the supported range");
        }
        return normalized;
    }

    private static long epochMillis(Instant value) {
        long millis = value.toEpochMilli();
        if (millis < 0) {
            throw new IllegalArgumentException("Timestamps must not precede the Unix epoch");
        }
        return millis;
    }

    public record LoginAccount(UserAccount user, PasswordHash passwordHash) { }

    public static final class UsernameTakenException extends SQLException {
        private UsernameTakenException() {
            super("Username is already registered");
        }
    }
}
