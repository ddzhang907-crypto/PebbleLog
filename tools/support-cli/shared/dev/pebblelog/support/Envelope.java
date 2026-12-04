package dev.pebblelog.support;

import com.google.crypto.tink.Configuration;
import com.google.crypto.tink.RegistryConfiguration;
import com.google.crypto.tink.hybrid.HybridConfig;
import com.google.crypto.tink.streamingaead.StreamingAeadConfig;
import com.google.crypto.tink.HybridDecrypt;
import com.google.crypto.tink.HybridEncrypt;
import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.Parameters;
import com.google.crypto.tink.StreamingAead;
import com.google.crypto.tink.TinkProtoKeysetFormat;
import com.google.crypto.tink.hybrid.PredefinedHybridParameters;
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;

/** External support envelope. Tink owns HPKE, key generation and authenticated stream framing. */
final class Envelope {
    private static final byte[] MAGIC = {'P', 'B', 'S', 'E', 1};
    static final int MAX_KEY_BYTES = 4096;
    private static final Parameters RECIPIENT = PredefinedHybridParameters.HPKE_X25519_HKDF_SHA256_AES_128_GCM;
    private static final Parameters SESSION = PredefinedStreamingAeadParameters.AES128_GCM_HKDF_1MB;

    private Envelope() {}
    private static Configuration registered;

    static synchronized Configuration configuration() throws GeneralSecurityException {
        if (registered == null) {
            HybridConfig.register();
            StreamingAeadConfig.register();
            registered = RegistryConfiguration.get();
        }
        return registered;
    }

    static KeysetHandle newRecipient() throws GeneralSecurityException {
        return KeysetHandle.generateNew(RECIPIENT, configuration());
    }

    static byte[] publicBytes(KeysetHandle privateKey) throws GeneralSecurityException {
        return TinkProtoKeysetFormat.serializeKeysetWithoutSecret(privateKey.getPublicKeysetHandle(), configuration());
    }

    private static void requireProfile(KeysetHandle key, Parameters parameters) throws GeneralSecurityException {
        if (key.size() != 1 || !parameters.equals(key.getPrimary().getKey().getParameters()))
            throw new GeneralSecurityException("unexpected_key_profile");
    }

    private static byte[] binding(byte[] publicBytes) throws GeneralSecurityException, IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(MAGIC);
        data.write(MessageDigest.getInstance("SHA-256").digest(publicBytes));
        return data.toByteArray();
    }

    private static byte[] header(byte[] binding, byte[] wrapped) throws IOException {
        if (wrapped.length == 0 || wrapped.length > MAX_KEY_BYTES) throw new IOException("invalid_wrapped_key");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.write(binding);
        out.writeShort(wrapped.length);
        out.write(wrapped);
        return bytes.toByteArray();
    }

    static KeysetHandle checkedRecipient(byte[] publicBytes) throws GeneralSecurityException {
        if (publicBytes.length == 0 || publicBytes.length > MAX_KEY_BYTES) throw new GeneralSecurityException("public_key_size");
        KeysetHandle recipient = TinkProtoKeysetFormat.parseKeysetWithoutSecret(publicBytes, configuration());
        requireProfile(recipient, RECIPIENT);
        return recipient;
    }

    static OutputStream encrypt(byte[] publicBytes, OutputStream destination) throws GeneralSecurityException, IOException {
        Configuration cfg = configuration();
        KeysetHandle recipient = checkedRecipient(publicBytes);
        byte[] context = binding(TinkProtoKeysetFormat.serializeKeysetWithoutSecret(recipient, cfg));
        KeysetHandle session = KeysetHandle.generateNew(SESSION, cfg);
        byte[] secret = TinkProtoKeysetFormat.serializeKeyset(session, InsecureSecretKeyAccess.get(), cfg);
        byte[] wrapped;
        try {
            wrapped = recipient.getPrimitive(cfg, HybridEncrypt.class).encrypt(secret, context);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        byte[] header = header(context, wrapped);
        StreamingAead stream = session.getPrimitive(cfg, StreamingAead.class);
        destination.write(header);
        return stream.newEncryptingStream(destination, header);
    }

    static InputStream decrypt(KeysetHandle recipient, InputStream source) throws GeneralSecurityException, IOException {
        requireProfile(recipient, RECIPIENT);
        Configuration cfg = configuration();
        byte[] expected = binding(publicBytes(recipient));
        byte[] received = new byte[expected.length];
        DataInputStream input = new DataInputStream(source);
        input.readFully(received);
        if (!MessageDigest.isEqual(expected, received)) throw new GeneralSecurityException("unknown_version_or_recipient");
        int size = input.readUnsignedShort();
        if (size == 0 || size > MAX_KEY_BYTES) throw new IOException("invalid_wrapped_key");
        byte[] wrapped = new byte[size];
        input.readFully(wrapped);
        byte[] secret = recipient.getPrimitive(cfg, HybridDecrypt.class).decrypt(wrapped, received);
        KeysetHandle session;
        try {
            session = TinkProtoKeysetFormat.parseKeyset(secret, InsecureSecretKeyAccess.get(), cfg);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        requireProfile(session, SESSION);
        return session.getPrimitive(cfg, StreamingAead.class).newDecryptingStream(input, header(received, wrapped));
    }
}
