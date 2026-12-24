package com.templateproject.api.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

// Mots de passe : BCrypt pour les nouveaux comptes.
// Les anciens comptes Node sont en scrypt (format "selHex:hashHex",
// paramètres Node par défaut N=16384, r=8, p=1, clé 64 octets) :
// on les vérifie ici, puis AuthService re-hash en BCrypt à la connexion.
@Service
public class PasswordService {

    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();

    public String encode(String password) {
        return bcrypt.encode(password);
    }

    public boolean isLegacyScrypt(String stored) {
        return stored != null && stored.matches("[0-9a-fA-F]{32}:[0-9a-fA-F]{128}");
    }

    public boolean matches(String password, String stored) {
        if (password == null || stored == null || stored.isBlank()) {
            return false;
        }
        if (isLegacyScrypt(stored)) {
            return matchesScrypt(password, stored);
        }
        try {
            return bcrypt.matches(password, stored);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean matchesScrypt(String password, String stored) {
        String[] parts = stored.split(":");
        // Node passe le sel en texte hexadécimal à scryptSync : ce sont les
        // octets du texte, pas les octets décodés. On fait pareil.
        byte[] salt = parts[0].getBytes(StandardCharsets.UTF_8);
        byte[] expected = HexFormat.of().parseHex(parts[1]);
        byte[] actual = scrypt(password.getBytes(StandardCharsets.UTF_8), salt, 16384, 8, 1, 64);
        return MessageDigest.isEqual(actual, expected);
    }

    // scrypt simple (RFC 7914), sans dépendance externe.
    static byte[] scrypt(byte[] password, byte[] salt, int n, int r, int p, int keyLength) {
        byte[] block = pbkdf2(password, salt, p * 128 * r);
        int[] words = new int[block.length / 4];
        for (int i = 0; i < words.length; i++) {
            words[i] = (block[i * 4] & 0xff) | ((block[i * 4 + 1] & 0xff) << 8)
                    | ((block[i * 4 + 2] & 0xff) << 16) | ((block[i * 4 + 3] & 0xff) << 24);
        }
        int blockWords = 32 * r;
        int[] x = new int[blockWords];
        int[] y = new int[blockWords];
        int[] v = new int[n * blockWords];
        for (int i = 0; i < p; i++) {
            System.arraycopy(words, i * blockWords, x, 0, blockWords);
            roMix(x, y, v, n, r);
            System.arraycopy(x, 0, words, i * blockWords, blockWords);
        }
        byte[] mixed = new byte[block.length];
        for (int i = 0; i < words.length; i++) {
            mixed[i * 4] = (byte) words[i];
            mixed[i * 4 + 1] = (byte) (words[i] >> 8);
            mixed[i * 4 + 2] = (byte) (words[i] >> 16);
            mixed[i * 4 + 3] = (byte) (words[i] >> 24);
        }
        return pbkdf2(password, mixed, keyLength);
    }

    private static void roMix(int[] x, int[] y, int[] v, int n, int r) {
        int blockWords = 32 * r;
        for (int i = 0; i < n; i++) {
            System.arraycopy(x, 0, v, i * blockWords, blockWords);
            blockMix(x, y, r);
            System.arraycopy(y, 0, x, 0, blockWords);
        }
        for (int i = 0; i < n; i++) {
            int last = (2 * r - 1) * 16;
            long integerify = (x[last] & 0xffffffffL) | ((long) x[last + 1] << 32);
            int j = (int) (integerify & (n - 1)); // n est une puissance de 2
            for (int k = 0; k < blockWords; k++) {
                x[k] ^= v[j * blockWords + k];
            }
            blockMix(x, y, r);
            System.arraycopy(y, 0, x, 0, blockWords);
        }
    }

    private static void blockMix(int[] x, int[] y, int r) {
        int[] block = new int[16];
        System.arraycopy(x, (2 * r - 1) * 16, block, 0, 16);
        for (int i = 0; i < 2 * r; i++) {
            for (int k = 0; k < 16; k++) {
                block[k] ^= x[i * 16 + k];
            }
            salsa208(block);
            int target = (i % 2 == 0) ? (i / 2) * 16 : (r + i / 2) * 16;
            System.arraycopy(block, 0, y, target, 16);
        }
    }

    private static void salsa208(int[] b) {
        int[] x = b.clone();
        for (int round = 0; round < 8; round += 2) {
            x[4] ^= rotate(x[0] + x[12], 7);
            x[8] ^= rotate(x[4] + x[0], 9);
            x[12] ^= rotate(x[8] + x[4], 13);
            x[0] ^= rotate(x[12] + x[8], 18);
            x[9] ^= rotate(x[5] + x[1], 7);
            x[13] ^= rotate(x[9] + x[5], 9);
            x[1] ^= rotate(x[13] + x[9], 13);
            x[5] ^= rotate(x[1] + x[13], 18);
            x[14] ^= rotate(x[10] + x[6], 7);
            x[2] ^= rotate(x[14] + x[10], 9);
            x[6] ^= rotate(x[2] + x[14], 13);
            x[10] ^= rotate(x[6] + x[2], 18);
            x[3] ^= rotate(x[15] + x[11], 7);
            x[7] ^= rotate(x[3] + x[15], 9);
            x[11] ^= rotate(x[7] + x[3], 13);
            x[15] ^= rotate(x[11] + x[7], 18);
            x[1] ^= rotate(x[0] + x[3], 7);
            x[2] ^= rotate(x[1] + x[0], 9);
            x[3] ^= rotate(x[2] + x[1], 13);
            x[0] ^= rotate(x[3] + x[2], 18);
            x[6] ^= rotate(x[5] + x[4], 7);
            x[7] ^= rotate(x[6] + x[5], 9);
            x[4] ^= rotate(x[7] + x[6], 13);
            x[5] ^= rotate(x[4] + x[7], 18);
            x[11] ^= rotate(x[10] + x[9], 7);
            x[8] ^= rotate(x[11] + x[10], 9);
            x[9] ^= rotate(x[8] + x[11], 13);
            x[10] ^= rotate(x[9] + x[8], 18);
            x[12] ^= rotate(x[15] + x[14], 7);
            x[13] ^= rotate(x[12] + x[15], 9);
            x[14] ^= rotate(x[13] + x[12], 13);
            x[15] ^= rotate(x[14] + x[13], 18);
        }
        for (int i = 0; i < 16; i++) {
            b[i] += x[i];
        }
    }

    private static int rotate(int value, int bits) {
        return (value << bits) | (value >>> (32 - bits));
    }

    // PBKDF2-HMAC-SHA256, une seule itération (comme scrypt l'exige).
    private static byte[] pbkdf2(byte[] password, byte[] salt, int keyLength) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(password, "HmacSHA256"));
            byte[] out = new byte[keyLength];
            int offset = 0;
            int blockIndex = 1;
            while (offset < keyLength) {
                mac.update(salt);
                mac.update((byte) (blockIndex >> 24));
                mac.update((byte) (blockIndex >> 16));
                mac.update((byte) (blockIndex >> 8));
                mac.update((byte) blockIndex);
                byte[] hash = mac.doFinal();
                int take = Math.min(hash.length, keyLength - offset);
                System.arraycopy(hash, 0, out, offset, take);
                offset += take;
                blockIndex++;
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("scrypt impossible", e);
        }
    }
}
