package com.example.customer.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Protege dados de clientes no cache e nos eventos e gera identificadores de cache para CPF. */
@Component
public class CustomerCipher {
    private final SecretKeySpec key;
    private final SecretKeySpec cacheKey;
    private final SecureRandom random = new SecureRandom();

    /** Valida a chave configurada e prepara uma chave separada para identificar CPFs no cache. */
    public CustomerCipher(@Value("${app.customer.crypto-key}") String encodedKey) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("CUSTOMER_ENCRYPTION_KEY must be base64-encoded 32-byte key", ex);
        }
        if (bytes.length != 32) {
            throw new IllegalArgumentException("CUSTOMER_ENCRYPTION_KEY must be base64-encoded 32-byte key");
        }
        key = new SecretKeySpec(bytes, "AES");
        cacheKey = new SecretKeySpec(hmac(new SecretKeySpec(bytes, "HmacSHA256"),
                "customer-cache-cpf-key:v1"), "HmacSHA256");
    }

    /** Gera uma chave determinística para localizar o CPF sem incluí-lo em texto aberto no Redis. */
    public String cacheCpfKey(String cpf) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(cacheKey, cpf));
    }

    /** Calcula o HMAC usado na derivação da chave e no identificador de CPF. */
    private static byte[] hmac(SecretKeySpec secret, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Customer cache key generation failed", ex);
        }
    }

    /** Cifra e autentica o conteúdo com um nonce aleatório e o contexto associado à operação. */
    public String encrypt(String plaintext, String context) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] result = new byte[nonce.length + encrypted.length];
            System.arraycopy(nonce, 0, result, 0, nonce.length);
            System.arraycopy(encrypted, 0, result, nonce.length, encrypted.length);
            return Base64.getEncoder().encodeToString(result);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Customer encryption failed", ex);
        }
    }

    /** Decifra o conteúdo somente se a autenticação e o contexto corresponderem aos originais. */
    public String decrypt(String encoded, String context) {
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length < 28) {
                throw new IllegalArgumentException("Invalid ciphertext");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, bytes, 0, 12));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid customer ciphertext", ex);
        }
    }
}
