package org.sagebionetworks.s3gateway;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class GatewayConfigTest {

	@TempDir
	private Path tempDir;

	@Test
	public void testFromEnvironmentWithEmptyEnvironment() {
		GatewayConfig expected = new GatewayConfig("http://backend:8080/services-repository-develop-SNAPSHOT", 8580,
				8581, Path.of("/gateway/master.key"), true, 30, Set.of());

		// call under test
		GatewayConfig config = GatewayConfig.fromEnvironment(Map.of());

		assertEquals(expected, config);
	}

	@Test
	public void testFromEnvironmentWithBlankValues() {
		Map<String, String> env = Map.of("SYNAPSE_ENDPOINT", " ", "S3_GATEWAY_PORT", "", "S3_GATEWAY_KEYS_PORT", "",
				"S3_GATEWAY_MASTER_KEY_FILE", "", "S3_GATEWAY_ALLOW_ANONYMOUS", "", "S3_GATEWAY_URL_TTL_SECONDS", "",
				"S3_GATEWAY_ALLOWED_APPS", " ");

		// call under test
		GatewayConfig config = GatewayConfig.fromEnvironment(env);

		assertEquals(GatewayConfig.fromEnvironment(Map.of()), config);
	}

	@Test
	public void testFromEnvironmentWithOverrides() {
		Map<String, String> env = Map.of("SYNAPSE_ENDPOINT", "https://repo-prod.prod.sagebase.org/",
				"S3_GATEWAY_PORT", "9580", "S3_GATEWAY_KEYS_PORT", " 9581 ", "S3_GATEWAY_MASTER_KEY_FILE",
				"/run/secrets/gateway.key", "S3_GATEWAY_ALLOW_ANONYMOUS", "FALSE", "S3_GATEWAY_URL_TTL_SECONDS", "60",
				"S3_GATEWAY_ALLOWED_APPS", " 100001, 100002 100001,", "UNRELATED", "ignored");
		GatewayConfig expected = new GatewayConfig("https://repo-prod.prod.sagebase.org", 9580, 9581,
				Path.of("/run/secrets/gateway.key"), false, 60, Set.of("100001", "100002"));

		// call under test
		GatewayConfig config = GatewayConfig.fromEnvironment(env);

		assertEquals(expected, config);
	}

	@Test
	public void testFromEnvironmentWithBadPort() {
		for (String port : new String[] { "http", "-1", "65536", "85.80" }) {
			String message = assertThrows(IllegalArgumentException.class, () -> {
				// call under test
				GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_PORT", port));
			}).getMessage();

			assertEquals("S3_GATEWAY_PORT: not a port number: " + port, message);
		}
	}

	@Test
	public void testFromEnvironmentWithSamePorts() {
		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_KEYS_PORT", "8580"));
		}).getMessage();

		assertEquals("S3_GATEWAY_PORT and S3_GATEWAY_KEYS_PORT are both 8580; they must differ", message);
	}

	@Test
	public void testFromEnvironmentWithBadBoolean() {
		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_ALLOW_ANONYMOUS", "no"));
		}).getMessage();

		assertEquals("S3_GATEWAY_ALLOW_ANONYMOUS: must be true or false, was: no", message);
	}

	@Test
	public void testFromEnvironmentWithBadTtl() {
		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_URL_TTL_SECONDS", "0"));
		}).getMessage();

		assertEquals("S3_GATEWAY_URL_TTL_SECONDS: must be 1 or more, was: 0", message);

		message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_URL_TTL_SECONDS", "14m"));
		}).getMessage();

		assertEquals("S3_GATEWAY_URL_TTL_SECONDS: not a whole number of seconds: 14m", message);
	}

	@Test
	public void testFromEnvironmentWithAllowedAppNotAClientId() {
		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_ALLOWED_APPS", "100001,cirro"));
		}).getMessage();

		assertEquals("S3_GATEWAY_ALLOWED_APPS: not a Synapse OAuth client ID (digits): cirro", message);
	}

	@Test
	public void testFromEnvironmentWithBadEndpoint() {
		for (String endpoint : new String[] { "backend:8080", "ftp://backend/x", "http://", "not a url" }) {
			assertThrows(IllegalArgumentException.class, () -> {
				// call under test
				GatewayConfig.fromEnvironment(Map.of("SYNAPSE_ENDPOINT", endpoint));
			}, endpoint);
		}
	}

	@Test
	public void testReadMasterKeyWithValidFile() throws Exception {
		byte[] key = new byte[64];
		for (int i = 0; i < key.length; i++) {
			key[i] = (byte) (i * 7);
		}
		Path file = tempDir.resolve("master.key");
		// as `openssl rand -base64 64` writes it: wrapped at 64 characters, with a final newline
		String encoded = Base64.getMimeEncoder(64, "\n".getBytes(US_ASCII)).encodeToString(key) + "\n";
		assertTrue(encoded.indexOf('\n') < encoded.length() - 1);
		Files.writeString(file, encoded, US_ASCII);
		GatewayConfig config = configWithKeyFile(file);

		// call under test
		byte[] masterKey = config.readMasterKey();

		assertArrayEquals(key, masterKey);
	}

	@Test
	public void testReadMasterKeyWithMissingFile() {
		Path file = tempDir.resolve("absent.key");
		GatewayConfig config = configWithKeyFile(file);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config.readMasterKey();
		}).getMessage();

		assertEquals("S3_GATEWAY_MASTER_KEY_FILE: there is no file at " + file
				+ "; write the base64 of at least 32 random bytes there, e.g. openssl rand -base64 32", message);
	}

	@Test
	public void testReadMasterKeyWithShortKey() throws Exception {
		Path file = tempDir.resolve("short.key");
		Files.writeString(file, Base64.getEncoder().encodeToString(new byte[31]), US_ASCII);
		GatewayConfig config = configWithKeyFile(file);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config.readMasterKey();
		}).getMessage();

		assertEquals("S3_GATEWAY_MASTER_KEY_FILE: " + file + " holds 31 bytes; the master key must be at least 32",
				message);
	}

	@Test
	public void testReadMasterKeyWithEmptyFile() throws Exception {
		Path file = tempDir.resolve("empty.key");
		Files.writeString(file, "\n", US_ASCII);
		GatewayConfig config = configWithKeyFile(file);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config.readMasterKey();
		}).getMessage();

		assertEquals("S3_GATEWAY_MASTER_KEY_FILE: " + file + " holds 0 bytes; the master key must be at least 32",
				message);
	}

	@Test
	public void testReadMasterKeyWithNotBase64() throws Exception {
		Path file = tempDir.resolve("raw.key");
		String notBase64 = "this-is-not*base64*but-a-secret-anyway!!";
		Files.writeString(file, notBase64, US_ASCII);
		GatewayConfig config = configWithKeyFile(file);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config.readMasterKey();
		}).getMessage();

		assertEquals("S3_GATEWAY_MASTER_KEY_FILE: " + file + " is not base64", message);
		assertFalse(message.contains("secret"));
	}

	@Test
	public void testReadMasterKeyWithDirectory() {
		GatewayConfig config = configWithKeyFile(tempDir);

		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config.readMasterKey();
		});
	}

	private static GatewayConfig configWithKeyFile(Path file) {
		return GatewayConfig.fromEnvironment(Map.of("S3_GATEWAY_MASTER_KEY_FILE", file.toString()));
	}
}
