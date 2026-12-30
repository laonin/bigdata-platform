import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.security.sasl.AuthenticationException;
import org.apache.hive.service.auth.PasswdAuthenticationProvider;

public final class Account71 implements PasswdAuthenticationProvider {
    @Override
    public void authenticate(String user, String password) throws AuthenticationException {
        try {
            if ("lab71".equals(user) && password != null && MessageDigest.isEqual(
                    Files.readAllBytes(Path.of("keys/account")), password.getBytes(StandardCharsets.UTF_8))) {
                return;
            }
        } catch (java.io.IOException ignored) {
            // Fail closed even if the ephemeral file disappeared.
        }
        throw new AuthenticationException("Rejected");
    }
}
