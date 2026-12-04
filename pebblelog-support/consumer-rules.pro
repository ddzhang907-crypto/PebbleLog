# Tink 1.24 references these newer platform classes in its X-Wing provider only.
# The PBSE recipient validator permits X25519 HPKE exclusively.
-dontwarn android.crypto.hpke.Hpke
-dontwarn android.crypto.hpke.Message
