import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Error that is shown to the user as a plain message (not a crash). */
class BusinessException extends RuntimeException {
    BusinessException(String message) { super(message); }
}

enum Perm { SEARCH, AVAILABILITY, SALE, ADD_PRODUCT, MOVE, ADJUST, RECEIVE, APPROVE, VIEW_INACTIVE }

class Roles {
    static final String GM = "General Manager", WAREHOUSE = "Warehouse Associate",
                        RETAIL = "Retail Associate", PARTS = "Parts Counter Staff";

    static Set<Perm> permissions(String role) {
        if (GM.equals(role)) return EnumSet.allOf(Perm.class);
        if (WAREHOUSE.equals(role)) return EnumSet.of(Perm.SEARCH, Perm.ADD_PRODUCT, Perm.MOVE, Perm.ADJUST, Perm.RECEIVE);
        if (RETAIL.equals(role) || PARTS.equals(role)) return EnumSet.of(Perm.SEARCH, Perm.AVAILABILITY, Perm.SALE);
        return EnumSet.noneOf(Perm.class);
    }

    static boolean can(Employee e, Perm p) { return e != null && permissions(e.EMP_Role).contains(p); }

    static void require(Employee e, Perm p) {
        if (!can(e, p)) throw new BusinessException("You are not authorized to use that function.");
    }
}

class AuthService {
    private static final int ITERATIONS = 20000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Db db;
    private final Map<String, Integer> resetTokens = new HashMap<>();
    static final int MAX_FAILURES = 5;
    static final long LOCK_MS = 15 * 60 * 1000L;
    private final Map<String, Integer> failures = new HashMap<>();
    private final Map<String, Long> lockedUntil = new HashMap<>();
    java.util.function.LongSupplier clock = System::currentTimeMillis;   // tests can move time forward
    java.util.function.Supplier<String> tokenGenerator = () -> String.format("%06d", RANDOM.nextInt(1_000_000));

    AuthService(Db db) { this.db = db; }

    /** UC-001: returns the signed-in employee or throws a business error. */
    Employee signIn(String email, String password) {
        String key = email == null ? "" : email.trim().toLowerCase();
        Long until = lockedUntil.get(key);
        if (until != null) {
            if (clock.getAsLong() < until) throw new BusinessException("Too many failed attempts. This account is locked for 15 minutes.");
            lockedUntil.remove(key); failures.remove(key);
        }
        Employee e = email == null ? null : db.find(Employee.class, x -> x.EMP_Email.equalsIgnoreCase(email.trim()));
        if (e == null || !e.EMP_Active || password == null || !verify(password, e.EMP_Password)) {
            if (failures.merge(key, 1, Integer::sum) >= MAX_FAILURES) lockedUntil.put(key, clock.getAsLong() + LOCK_MS);
            throw new BusinessException("Invalid email or password.");
        }
        failures.remove(key);
        return e;
    }

    /** Creates a one-time reset token for an active account. Unknown emails are rejected. */
    String requestReset(String email) {
        Employee e = email == null ? null : db.find(Employee.class, x -> x.EMP_Email.equalsIgnoreCase(email.trim()) && x.EMP_Active);
        if (e == null) throw new BusinessException("No active account was found for that email.");
        String token = tokenGenerator.get();
        resetTokens.put(token, e.EMP_Id);
        return token;
    }

    void resetPassword(String token, String newPassword) {
        Integer id = token == null ? null : resetTokens.get(token);
        if (id == null) throw new BusinessException("That reset code is not valid.");
        String problem = passwordProblem(newPassword);
        if (problem != null) throw new BusinessException(problem);
        db.txVoid(() -> db.find(Employee.class, x -> x.EMP_Id == id).EMP_Password = hash(newPassword));
        resetTokens.remove(token);
    }

    static String passwordProblem(String p) {
        if (p == null || p.length() < 8) return "Password must be at least 8 characters.";
        boolean digit = false, special = false;
        for (char ch : p.toCharArray()) {
            if (Character.isDigit(ch)) digit = true;
            else if (!Character.isLetter(ch)) special = true;
        }
        if (!digit) return "Password must contain at least one digit.";
        if (!special) return "Password must contain at least one special character.";
        return null;
    }

    static String hash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(pbkdf2(password, salt));
    }

    static boolean verify(String password, String stored) {
        if (stored == null || !stored.contains(":")) return false;
        String[] parts = stored.split(":");
        byte[] salt = Base64.getDecoder().decode(parts[0]);
        byte[] expected = Base64.getDecoder().decode(parts[1]);
        return java.security.MessageDigest.isEqual(expected, pbkdf2(password, salt));
    }

    private static byte[] pbkdf2(String password, byte[] salt) {
        try {
            KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
