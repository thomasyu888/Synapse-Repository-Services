package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A {@link KeyVault} that seals the token into the access key ID with AES-256-GCM, under a key derived from the
 * gateway's master key, and derives the secret from the access key ID with HMAC-SHA256. Changing the master key ends
 * every key it issued.
 * <p>
 * Two formats, told apart by their prefix: {@value #ACCESS_KEY_PREFIX} seals the token alone, and
 * {@value #EXPIRING_ACCESS_KEY_PREFIX} seals the key's expiry (epoch seconds, 8 bytes) before the token.
 */
public class AesKeyVault implements KeyVault {

	/** Every access key ID without an expiry starts with this; the "1" names its format. */
	public static final String ACCESS_KEY_PREFIX = "SYN1";
	/** Every access key ID with an expiry starts with this. */
	public static final String EXPIRING_ACCESS_KEY_PREFIX = "SYN2";
	public static final int MIN_MASTER_KEY_BYTES = 32;

	private static final String ENCRYPTION_KEY_LABEL = "s3-gateway/v1/encrypt";
	private static final String SECRET_KEY_LABEL = "s3-gateway/v1/secret";
	// Each format authenticates its own label, so a payload sealed in one never opens as the other
	private static final Format LASTING = new Format(ACCESS_KEY_PREFIX, "s3-gateway/v1", false);
	private static final Format EXPIRING = new Format(EXPIRING_ACCESS_KEY_PREFIX, "s3-gateway/v2", true);
	private static final String CIPHER = "AES/GCM/NoPadding";
	private static final String HMAC = "HmacSHA256";
	private static final int NONCE_BYTES = 12;
	private static final int TAG_BITS = 128;
	private static final int TAG_BYTES = TAG_BITS / 8;

	// URL-safe, so that an access key ID has no '/' (which splits a V4 credential scope) and no ':' (which splits a V2
	// Authorization header)
	private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
	private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

	private final SecretKeySpec encryptionKey;
	private final SecretKeySpec secretKey;
	private final SecureRandom random = new SecureRandom();

	/**
	 * @param masterKey at least {@value #MIN_MASTER_KEY_BYTES} random bytes
	 */
	public AesKeyVault(byte[] masterKey) {
		if (masterKey == null || masterKey.length < MIN_MASTER_KEY_BYTES) {
			throw new IllegalArgumentException("The master key must be at least " + MIN_MASTER_KEY_BYTES + " bytes");
		}
		// One key per purpose, so the encryption key never serves as a MAC key and the reverse
		this.encryptionKey = new SecretKeySpec(hmac(new SecretKeySpec(masterKey, HMAC), ENCRYPTION_KEY_LABEL), "AES");
		this.secretKey = new SecretKeySpec(hmac(new SecretKeySpec(masterKey, HMAC), SECRET_KEY_LABEL), HMAC);
	}

	@Override
	public IssuedKey issue(String synapseToken) {
		return seal(LASTING, tokenBytes(synapseToken));
	}

	@Override
	public IssuedKey issue(String synapseToken, Instant expiresAt) {
		Objects.requireNonNull(expiresAt, "expiresAt");
		byte[] token = tokenBytes(synapseToken);
		byte[] plaintext = ByteBuffer.allocate(Long.BYTES + token.length).putLong(expiresAt.getEpochSecond())
				.put(token).array();
		return seal(EXPIRING, plaintext);
	}

	@Override
	public Optional<OpenedKey> open(String accessKeyId) {
		Format format = accessKeyId == null ? null
				: accessKeyId.startsWith(LASTING.prefix()) ? LASTING
				: accessKeyId.startsWith(EXPIRING.prefix()) ? EXPIRING : null;
		if (format == null) {
			return Optional.empty();
		}
		String encoded = accessKeyId.substring(format.prefix().length());
		byte[] payload;
		try {
			payload = DECODER.decode(encoded);
		} catch (IllegalArgumentException e) {
			return Optional.empty();
		}
		// The decoder accepts padding and ignores the unused low bits of the last character, so several spellings
		// decode to the same bytes. Only the one this vault wrote is its key.
		if (!ENCODER.encodeToString(payload).equals(encoded)) {
			return Optional.empty();
		}
		if (payload.length <= NONCE_BYTES + TAG_BYTES) {
			return Optional.empty();
		}
		byte[] nonce = new byte[NONCE_BYTES];
		byte[] sealed = new byte[payload.length - NONCE_BYTES];
		ByteBuffer.wrap(payload).get(nonce).get(sealed);
		byte[] plaintext;
		try {
			plaintext = cipher(Cipher.DECRYPT_MODE, nonce, format).doFinal(sealed);
		} catch (GeneralSecurityException e) {
			// a tag that does not verify: tampered with, sealed under another master key, or in the other format
			return Optional.empty();
		}
		String secret = secretFor(accessKeyId);
		if (!format.expires()) {
			return Optional.of(new OpenedKey(secret, new String(plaintext, UTF_8)));
		}
		if (plaintext.length <= Long.BYTES) {
			return Optional.empty();
		}
		ByteBuffer buffer = ByteBuffer.wrap(plaintext);
		Instant expiresAt = Instant.ofEpochSecond(buffer.getLong());
		byte[] token = new byte[buffer.remaining()];
		buffer.get(token);
		return Optional.of(new OpenedKey(secret, new String(token, UTF_8), expiresAt));
	}

	private IssuedKey seal(Format format, byte[] plaintext) {
		byte[] nonce = new byte[NONCE_BYTES];
		random.nextBytes(nonce);
		byte[] sealed;
		try {
			sealed = cipher(Cipher.ENCRYPT_MODE, nonce, format).doFinal(plaintext);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("AES-GCM is unavailable", e);
		}
		byte[] payload = ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
		String accessKeyId = format.prefix() + ENCODER.encodeToString(payload);
		return new IssuedKey(accessKeyId, secretFor(accessKeyId));
	}

	private static byte[] tokenBytes(String synapseToken) {
		if (synapseToken == null || synapseToken.isEmpty()) {
			throw new IllegalArgumentException("A token is required");
		}
		return synapseToken.getBytes(UTF_8);
	}

	private String secretFor(String accessKeyId) {
		return ENCODER.encodeToString(hmac(secretKey, accessKeyId));
	}

	// A Cipher holds state between init and doFinal, so each call gets its own
	private Cipher cipher(int mode, byte[] nonce, Format format) throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance(CIPHER);
		cipher.init(mode, encryptionKey, new GCMParameterSpec(TAG_BITS, nonce));
		cipher.updateAAD(format.associatedData().getBytes(UTF_8));
		return cipher;
	}

	private static byte[] hmac(SecretKeySpec key, String data) {
		try {
			Mac mac = Mac.getInstance(HMAC);
			mac.init(key);
			return mac.doFinal(data.getBytes(UTF_8));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 is unavailable", e);
		}
	}

	/** An access key ID format: its prefix, the label its seal authenticates, and whether it carries an expiry. */
	private record Format(String prefix, String associatedData, boolean expires) {
	}
}
