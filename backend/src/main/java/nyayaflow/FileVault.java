package nyayaflow;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Stores uploads and page images encrypted (AES-256-GCM). The file name is bound in, so files can't be swapped. */
@Component
public class FileVault {
    private final Path dir;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    FileVault(App.Settings settings) {
        byte[] raw = Base64.getDecoder().decode(settings.fileKey());
        if (raw.length != 32) throw new IllegalStateException("FILE_KEY must be 32 bytes, base64");
        key = new SecretKeySpec(raw, "AES");
        dir = settings.filesDir();
    }

    public void save(UUID documentId, String name, byte[] data) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, iv, documentId + "/" + name).doFinal(data);
            Path file = dir.resolve(documentId.toString()).resolve(name);
            Files.createDirectories(file.getParent());
            byte[] out = Arrays.copyOf(iv, 12 + sealed.length);
            System.arraycopy(sealed, 0, out, 12, sealed.length);
            Files.write(file, out);
        } catch (IOException e) { throw new UncheckedIOException(e);
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public byte[] read(UUID documentId, String name) {
        try {
            byte[] in = Files.readAllBytes(dir.resolve(documentId.toString()).resolve(name));
            return cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(in, 12), documentId + "/" + name).doFinal(in, 12, in.length - 12);
        } catch (IOException e) { throw new UncheckedIOException(e);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Stored file is damaged or the key changed", e); }
    }

    private Cipher cipher(int mode, byte[] iv, String name) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, iv));
        c.updateAAD(name.getBytes());
        return c;
    }

    public static String sha256(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
