package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.s3gateway.keys.KeyVault.IssuedKey;
import org.sagebionetworks.s3gateway.keys.KeyVault.OpenedKey;

public class AesKeyVaultTest {

	// shaped like a Synapse access token: a JWT, with '.', '-' and '_' in it
	private static final String TOKEN = "eyJ0eXAiOiJKV1QiLCJraWQiOiJXN05OOldMSlQ6SjVSSzpMN1RMOlQ3TDc6M1ZYNjpKRU9VOjY0NFI6VTNJWDo1S1oyOjdaQ0s6"
			+ "RlBUSCIsImFsZyI6IlJTMjU2In0.eyJhY2Nlc3MiOnsic2NvcGUiOlsidmlldyIsImRvd25sb2FkIl19LCJzdWIiOiIzMzUwMzk2In0"
			+ ".c2lnbmF0dXJlLW9mLXRoZS10b2tlbi1fLQ";
	private static final Instant EXPIRES_AT = Instant.parse("2026-12-12T13:00:00Z");
	private static final String BASE64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

	private byte[] masterKey;
	private AesKeyVault vault;

	@BeforeEach
	public void before() {
		masterKey = new byte[32];
		for (int i = 0; i < masterKey.length; i++) {
			masterKey[i] = (byte) i;
		}
		vault = new AesKeyVault(masterKey);
	}

	@Test
	public void testIssueAndOpenWithRoundTrip() {
		// call under test
		IssuedKey issued = vault.issue(TOKEN);

		assertTrue(issued.accessKeyId().startsWith(AesKeyVault.ACCESS_KEY_PREFIX));
		assertTrue(issued.accessKeyId().chars().allMatch(c -> BASE64URL_ALPHABET.indexOf(c) >= 0
				|| AesKeyVault.ACCESS_KEY_PREFIX.indexOf(c) >= 0));
		// 32 bytes of HMAC-SHA256, base64url without padding
		assertEquals(43, issued.secretAccessKey().length());

		// call under test
		Optional<OpenedKey> opened = vault.open(issued.accessKeyId());

		assertEquals(Optional.of(new OpenedKey(issued.secretAccessKey(), TOKEN)), opened);
	}

	@Test
	public void testOpenWithSameMasterKeyInAnotherVault() {
		IssuedKey issued = vault.issue(TOKEN);

		// call under test
		Optional<OpenedKey> opened = new AesKeyVault(masterKey.clone()).open(issued.accessKeyId());

		assertEquals(Optional.of(new OpenedKey(issued.secretAccessKey(), TOKEN)), opened);
	}

	@Test
	public void testOpenWithKeyFromAnotherMasterKey() {
		byte[] otherMasterKey = masterKey.clone();
		otherMasterKey[0] ^= 1;
		IssuedKey issued = new AesKeyVault(otherMasterKey).issue(TOKEN);

		// call under test
		Optional<OpenedKey> opened = vault.open(issued.accessKeyId());

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testOpenWithAnyCharacterTamperedWith() {
		String accessKeyId = vault.issue(TOKEN).accessKeyId();
		for (int i = 0; i < accessKeyId.length(); i++) {
			char original = accessKeyId.charAt(i);
			for (char replacement : new char[] { 'A', 'B', 'z', '-' }) {
				if (replacement == original) {
					continue;
				}
				String tampered = accessKeyId.substring(0, i) + replacement + accessKeyId.substring(i + 1);

				// call under test
				Optional<OpenedKey> opened = vault.open(tampered);

				assertEquals(Optional.empty(), opened, "character " + i + " replaced by " + replacement);
			}
		}
	}

	@Test
	public void testOpenWithAnyByteTamperedWith() {
		String accessKeyId = vault.issue(TOKEN).accessKeyId();
		byte[] payload = Base64.getUrlDecoder().decode(accessKeyId.substring(AesKeyVault.ACCESS_KEY_PREFIX.length()));
		for (int i = 0; i < payload.length; i++) {
			byte[] tampered = payload.clone();
			tampered[i] ^= 0x01;
			String tamperedId = AesKeyVault.ACCESS_KEY_PREFIX
					+ Base64.getUrlEncoder().withoutPadding().encodeToString(tampered);

			// call under test
			Optional<OpenedKey> opened = vault.open(tamperedId);

			assertEquals(Optional.empty(), opened, "byte " + i);
		}
	}

	@Test
	public void testOpenWithPaddingAdded() {
		String accessKeyId = vault.issue("t").accessKeyId();
		// 12 + 1 + 16 = 29 bytes, whose base64 ends in one "=" when padded
		String padded = accessKeyId + "=";

		// call under test
		Optional<OpenedKey> opened = vault.open(padded);

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testOpenWithTruncatedKey() {
		String accessKeyId = vault.issue(TOKEN).accessKeyId();

		// call under test
		Optional<OpenedKey> opened = vault.open(accessKeyId.substring(0, accessKeyId.length() - 4));

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testOpenWithoutPrefix() {
		String accessKeyId = vault.issue(TOKEN).accessKeyId();

		// call under test
		Optional<OpenedKey> opened = vault.open(accessKeyId.substring(AesKeyVault.ACCESS_KEY_PREFIX.length()));

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testOpenWithOtherPrefix() {
		String accessKeyId = vault.issue(TOKEN).accessKeyId();

		// call under test
		Optional<OpenedKey> opened = vault.open("SYN2" + accessKeyId.substring(AesKeyVault.ACCESS_KEY_PREFIX.length()));

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testOpenWithGarbage() {
		for (String garbage : new String[] { "", "SYN1", "SYN1!!!not base64!!!", "SYN1AAAA", "SYN1" + "A".repeat(38),
				"AKIAIOSFODNN7EXAMPLE", "SYN1" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]) }) {

			// call under test
			Optional<OpenedKey> opened = vault.open(garbage);

			assertEquals(Optional.empty(), opened, garbage);
		}
	}

	@Test
	public void testOpenWithNull() {
		// call under test
		Optional<OpenedKey> opened = vault.open(null);

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testIssueWithSameTokenTwice() {
		// call under test
		IssuedKey first = vault.issue(TOKEN);
		IssuedKey second = vault.issue(TOKEN);

		assertNotEquals(first.accessKeyId(), second.accessKeyId());
		assertNotEquals(first.secretAccessKey(), second.secretAccessKey());
		assertEquals(TOKEN, vault.open(first.accessKeyId()).orElseThrow().synapseToken());
		assertEquals(TOKEN, vault.open(second.accessKeyId()).orElseThrow().synapseToken());
	}

	@Test
	public void testIssueWithTokenOfSynapseSize() {
		String token = "x".repeat(1100);

		// call under test
		IssuedKey issued = vault.issue(token);

		// "SYN1" and the base64 of 12 + 1100 + 16 bytes, well inside Jetty's 8 KB of headers
		assertEquals(4 + 1504, issued.accessKeyId().length());
		assertEquals(token, vault.open(issued.accessKeyId()).orElseThrow().synapseToken());
	}

	@Test
	public void testIssueWithNonAsciiToken() {
		String token = "tökén-中";

		// call under test
		IssuedKey issued = vault.issue(token);

		assertEquals(token, vault.open(issued.accessKeyId()).orElseThrow().synapseToken());
	}

	@Test
	public void testIssueWithEmptyToken() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			vault.issue("");
		});
	}

	@Test
	public void testIssueWithExpiryAndOpen() {
		// call under test
		IssuedKey issued = vault.issue(TOKEN, EXPIRES_AT);

		assertTrue(issued.accessKeyId().startsWith(AesKeyVault.EXPIRING_ACCESS_KEY_PREFIX));
		assertEquals(43, issued.secretAccessKey().length());

		// call under test
		Optional<OpenedKey> opened = vault.open(issued.accessKeyId());

		assertEquals(Optional.of(new OpenedKey(issued.secretAccessKey(), TOKEN, EXPIRES_AT)), opened);
	}

	@Test
	public void testIssueWithExpiryInFractionsOfASecond() {
		// call under test
		IssuedKey issued = vault.issue(TOKEN, EXPIRES_AT.plusMillis(999));

		assertEquals(EXPIRES_AT, vault.open(issued.accessKeyId()).orElseThrow().expiresAt());
	}

	@Test
	public void testOpenWithExpiringKeyPastItsExpiry() {
		IssuedKey issued = vault.issue(TOKEN, Instant.EPOCH);

		// call under test
		Optional<OpenedKey> opened = vault.open(issued.accessKeyId());

		// the vault only reads the expiry; the locator refuses the key
		assertEquals(Optional.of(new OpenedKey(issued.secretAccessKey(), TOKEN, Instant.EPOCH)), opened);
	}

	@Test
	public void testOpenWithExpiringKeyUnderTheOtherPrefix() {
		String accessKeyId = vault.issue(TOKEN, EXPIRES_AT).accessKeyId();
		String asLasting = AesKeyVault.ACCESS_KEY_PREFIX
				+ accessKeyId.substring(AesKeyVault.EXPIRING_ACCESS_KEY_PREFIX.length());

		// call under test
		Optional<OpenedKey> opened = vault.open(asLasting);

		// each format's seal authenticates its own label, so the expiry cannot be dropped by renaming the key
		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testOpenWithExpiringKeyAnyByteTamperedWith() {
		String accessKeyId = vault.issue(TOKEN, EXPIRES_AT).accessKeyId();
		byte[] payload = Base64.getUrlDecoder()
				.decode(accessKeyId.substring(AesKeyVault.EXPIRING_ACCESS_KEY_PREFIX.length()));
		for (int i = 0; i < payload.length; i++) {
			byte[] tampered = payload.clone();
			tampered[i] ^= 0x01;
			String tamperedId = AesKeyVault.EXPIRING_ACCESS_KEY_PREFIX
					+ Base64.getUrlEncoder().withoutPadding().encodeToString(tampered);

			// call under test
			Optional<OpenedKey> opened = vault.open(tamperedId);

			assertEquals(Optional.empty(), opened, "byte " + i);
		}
	}

	@Test
	public void testOpenWithExpiringKeyFromAnotherMasterKey() {
		byte[] otherMasterKey = masterKey.clone();
		otherMasterKey[0] ^= 1;
		IssuedKey issued = new AesKeyVault(otherMasterKey).issue(TOKEN, EXPIRES_AT);

		// call under test
		Optional<OpenedKey> opened = vault.open(issued.accessKeyId());

		assertEquals(Optional.empty(), opened);
	}

	@Test
	public void testIssueWithExpiryAndSecretDerivedFromAccessKeyId() throws Exception {
		// call under test
		IssuedKey issued = vault.issue(TOKEN, EXPIRES_AT);

		byte[] secretKey = hmacSha256(masterKey, "s3-gateway/v1/secret");
		String expectedSecret = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(hmacSha256(secretKey, issued.accessKeyId()));
		assertEquals(expectedSecret, issued.secretAccessKey());
	}

	@Test
	public void testIssueWithExpiryAndEmptyToken() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			vault.issue("", EXPIRES_AT);
		});
	}

	@Test
	public void testIssueWithNullExpiry() {
		assertThrows(NullPointerException.class, () -> {
			// call under test
			vault.issue(TOKEN, null);
		});
	}

	@Test
	public void testConstructorWithShortMasterKey() {
		byte[] shortKey = Arrays.copyOf(masterKey, 31);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			new AesKeyVault(shortKey);
		}).getMessage();

		assertEquals("The master key must be at least 32 bytes", message);
	}

	@Test
	public void testConstructorWithNullMasterKey() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			new AesKeyVault(null);
		});
	}

	@Test
	public void testConstructorWithLongerMasterKey() {
		// not zeros: HMAC pads a key shorter than its block with zeros, so trailing zero bytes would leave it the same
		byte[] longKey = Arrays.copyOf(masterKey, 64);
		Arrays.fill(longKey, 32, 64, (byte) 0x5c);
		AesKeyVault longVault = new AesKeyVault(longKey);

		// call under test
		IssuedKey issued = longVault.issue(TOKEN);

		assertEquals(TOKEN, longVault.open(issued.accessKeyId()).orElseThrow().synapseToken());
		assertEquals(Optional.empty(), vault.open(issued.accessKeyId()));
	}

	@Test
	public void testIssueWithSecretDerivedFromAccessKeyId() throws Exception {
		// call under test
		IssuedKey issued = vault.issue(TOKEN);

		byte[] secretKey = hmacSha256(masterKey, "s3-gateway/v1/secret");
		String expectedSecret = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(hmacSha256(secretKey, issued.accessKeyId()));
		assertEquals(expectedSecret, issued.secretAccessKey());
	}

	private static byte[] hmacSha256(byte[] key, String data) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key, "HmacSHA256"));
		return mac.doFinal(data.getBytes(UTF_8));
	}
}
