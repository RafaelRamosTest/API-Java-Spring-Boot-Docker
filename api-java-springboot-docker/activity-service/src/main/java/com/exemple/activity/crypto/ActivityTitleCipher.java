package com.exemple.activity.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

@Component
public class ActivityTitleCipher {

    private static final String PREFIX = "v1:";
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public ActivityTitleCipher(@Value("${ACTIVITY_ENCRYPTION_KEY}") String encodedKey) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("ACTIVITY_ENCRYPTION_KEY deve estar em Base64", e);
        }
        if (keyBytes.length != 32) {
            throw new IllegalArgumentException("ACTIVITY_ENCRYPTION_KEY deve conter 32 bytes em Base64");
        }
        key = new SecretKeySpec(keyBytes, "AES");
    }

    public String encrypt(String title, String activityId, String userId) {
        if (title == null) {
            return null;
        }
        byte[] nonce = new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, nonce, activityId, userId);
            byte[] encrypted = cipher.doFinal(title.getBytes(StandardCharsets.UTF_8));
            byte[] result = ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
            return PREFIX + Base64.getEncoder().encodeToString(result);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Falha ao criptografar título da atividade", e);
        }
    }

    public String decrypt(String value, String activityId, String userId) {
        if (value == null || !value.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Formato de título criptografado inválido");
        }
        try {
            byte[] data = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (data.length < NONCE_LENGTH + TAG_BITS / 8) {
                throw new IllegalArgumentException("Título criptografado incompleto");
            }
            byte[] nonce = new byte[NONCE_LENGTH];
            ByteBuffer.wrap(data).get(nonce);
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, nonce, activityId, userId);
            return new String(cipher.doFinal(data, NONCE_LENGTH, data.length - NONCE_LENGTH), StandardCharsets.UTF_8);
        } catch (AEADBadTagException e) {
            throw new IllegalStateException("Falha de autenticação do título criptografado", e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Falha ao descriptografar título da atividade", e);
        }
    }

    private Cipher cipher(int mode, byte[] nonce, String activityId, String userId) throws GeneralSecurityException {
        if (activityId == null || activityId.isBlank() || userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("ID e usuário são necessários para proteger o título");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        byte[] id = activityId.getBytes(StandardCharsets.UTF_8);
        byte[] user = userId.getBytes(StandardCharsets.UTF_8);
        cipher.updateAAD(ByteBuffer.allocate(8 + id.length + user.length)
                .putInt(id.length).put(id).putInt(user.length).put(user).array());
        return cipher;
    }
}
