package dev.pebblelog.support;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.TinkProtoKeysetFormat;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class SupportCli {
    private SupportCli() {}

    private static FileAttribute<?> privateMode(Path directory) throws IOException {
        var store = Files.getFileStore(directory);
        if (store.supportsFileAttributeView("posix"))
            return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        if (!store.supportsFileAttributeView("acl")) throw new IOException("private_file_permissions_unavailable");
        var lookup = directory.getFileSystem().getUserPrincipalLookupService();
        var owner = lookup.lookupPrincipalByName(System.getProperty("user.name"));
        var entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        return new FileAttribute<List<AclEntry>>() {
            public String name() { return "acl:acl"; }
            public List<AclEntry> value() { return List.of(entry); }
        };
    }

    private static OutputStream newPrivateOutput(Path path) throws IOException {
        var opts = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return Channels.newOutputStream(Files.newByteChannel(path, opts, privateMode(path.toAbsolutePath().getParent())));
    }

    static void keygen(Path publicFile, Path privateFile) throws GeneralSecurityException, IOException {
        KeysetHandle pair = Envelope.newRecipient();
        byte[] secret = TinkProtoKeysetFormat.serializeKeyset(pair, InsecureSecretKeyAccess.get(), Envelope.configuration());
        boolean privateCreated = false, publicCreated = false, complete = false;
        try {
            try (OutputStream out = newPrivateOutput(privateFile)) {
                privateCreated = true;
                out.write(secret);
            }
            try (OutputStream out = Files.newOutputStream(publicFile, StandardOpenOption.CREATE_NEW)) {
                publicCreated = true;
                out.write(Envelope.publicBytes(pair));
            }
            complete = true;
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (!complete) {
                if (privateCreated) Files.deleteIfExists(privateFile);
                if (publicCreated) Files.deleteIfExists(publicFile);
            }
        }
    }

    private static KeysetHandle readPrivate(Path path) throws IOException, GeneralSecurityException {
        try (InputStream input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(Envelope.MAX_KEY_BYTES + 1);
            try {
                if (bytes.length > Envelope.MAX_KEY_BYTES) throw new IOException("key_too_large");
                return TinkProtoKeysetFormat.parseKeyset(bytes, InsecureSecretKeyAccess.get(), Envelope.configuration());
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    private static InputStream replay(FileChannel channel) throws IOException {
        channel.position(0);
        return new FilterInputStream(Channels.newInputStream(channel)) {
            @Override public void close() { /* Owned by the enclosing ciphertext snapshot. */ }
        };
    }

    static void decrypt(Path privateFile, Path inputFile, Path output) throws IOException, GeneralSecurityException {
        KeysetHandle recipient = readPrivate(privateFile);
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        Path snapshot = temp.resolve("pebblelog-cipher-" + UUID.randomUUID());
        var modes = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE,
                StandardOpenOption.DELETE_ON_CLOSE);
        try (FileChannel channel = FileChannel.open(snapshot, modes, privateMode(temp))) {
            try (InputStream source = Files.newInputStream(inputFile)) {
                source.transferTo(Channels.newOutputStream(channel));
            }
            try (InputStream verified = Envelope.decrypt(recipient, replay(channel))) {
                verified.transferTo(OutputStream.nullOutputStream());
            }
            boolean created = false, complete = false;
            try {
                try (InputStream clear = Envelope.decrypt(recipient, replay(channel)); OutputStream out = newPrivateOutput(output)) {
                    created = true;
                    clear.transferTo(out);
                }
                complete = true;
            } finally {
                if (created && !complete) Files.deleteIfExists(output);
            }
        }
    }

    public static void main(String[] args) {
        try {
            if (args.length == 3 && args[0].equals("keygen")) keygen(Path.of(args[1]), Path.of(args[2]));
            else if (args.length == 2 && args[0].equals("public")) {
                try (InputStream input = Files.newInputStream(Path.of(args[1]))) {
                    byte[] candidate = input.readNBytes(Envelope.MAX_KEY_BYTES + 1);
                    try {
                        KeysetHandle key = Envelope.checkedRecipient(candidate);
                        byte[] canonical = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(key, Envelope.configuration());
                        System.out.println(java.util.Base64.getEncoder().encodeToString(canonical));
                    } finally { Arrays.fill(candidate, (byte) 0); }
                }
            } else if (args.length == 4 && args[0].equals("decrypt"))
                decrypt(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
            else {
                System.err.println("Usage: support-cli keygen PUBLIC PRIVATE | public PUBLIC | decrypt PRIVATE SUPPORT.pbse OUTPUT.zip");
                System.exit(2);
            }
        } catch (GeneralSecurityException | IOException | RuntimeException failure) {
            System.err.println("Operation failed (" + failure.getClass().getSimpleName() + "). Check key, input and destination.");
            System.exit(1);
        }
    }
}
