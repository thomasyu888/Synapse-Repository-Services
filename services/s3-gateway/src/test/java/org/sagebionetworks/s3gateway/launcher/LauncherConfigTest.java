package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class LauncherConfigTest {

	@TempDir
	private Path tempDir;

	@Test
	public void testFromEnvironmentWithEmptyEnvironment() {
		LauncherConfig expected = new LauncherConfig("http://backend:8080/services-repository-develop-SNAPSHOT", 8582,
				"http://127.0.0.1:8582", "http://s3-gateway:8581", "http://127.0.0.1:8580",
				Path.of("/launcher/app.env"));

		// call under test
		LauncherConfig config = LauncherConfig.fromEnvironment(Map.of());

		assertEquals(expected, config);
	}

	@Test
	public void testFromEnvironmentWithOverrides() {
		Map<String, String> env = Map.of("SYNAPSE_ENDPOINT", "https://repo-prod.prod.sagebase.org/",
				"S3_LAUNCHER_PORT", " 9582 ", "S3_LAUNCHER_PUBLIC_URL", "https://launcher.example.org/",
				"S3_LAUNCHER_STS_URL", "https://s3.example.org:8581", "S3_LAUNCHER_S3_ENDPOINT",
				"https://s3.example.org", "S3_LAUNCHER_APP_FILE", "/run/secrets/app.env");
		LauncherConfig expected = new LauncherConfig("https://repo-prod.prod.sagebase.org", 9582,
				"https://launcher.example.org", "https://s3.example.org:8581", "https://s3.example.org",
				Path.of("/run/secrets/app.env"));

		// call under test
		LauncherConfig config = LauncherConfig.fromEnvironment(env);

		assertEquals(expected, config);
	}

	@Test
	public void testFromEnvironmentWithPublicUrlNotOne() {
		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			LauncherConfig.fromEnvironment(Map.of("S3_LAUNCHER_PUBLIC_URL", "ftp://launcher.example.org"));
		}).getMessage();

		assertEquals("S3_LAUNCHER_PUBLIC_URL: not an http or https URL: ftp://launcher.example.org", message);
	}

	@Test
	public void testReadApp() throws Exception {
		Path file = tempDir.resolve("app.env");
		Files.writeString(file, "# the launcher's Synapse OAuth app\n\nS3_LAUNCHER_CLIENT_ID=100001\n"
				+ "S3_LAUNCHER_CLIENT_SECRET = s3cret=with=equals \nOTHER=ignored\n", UTF_8);

		// call under test
		OAuthApp app = config(file).readApp();

		assertEquals(new OAuthApp("100001", "s3cret=with=equals"), app);
	}

	@Test
	public void testReadAppWithFileMissing() {
		Path file = tempDir.resolve("missing.env");

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config(file).readApp();
		}).getMessage();

		assertEquals("S3_LAUNCHER_APP_FILE: cannot read " + file + "; it holds the launcher's Synapse OAuth app,"
				+ " S3_LAUNCHER_CLIENT_ID=<id> and S3_LAUNCHER_CLIENT_SECRET=<secret>", message);
	}

	@Test
	public void testReadAppWithClientIdMissingOrNotOne() throws Exception {
		Path file = tempDir.resolve("app.env");
		for (String content : new String[] { "S3_LAUNCHER_CLIENT_SECRET=s3cret\n",
				"S3_LAUNCHER_CLIENT_ID=cirro\nS3_LAUNCHER_CLIENT_SECRET=s3cret\n" }) {
			Files.writeString(file, content, UTF_8);

			String message = assertThrows(IllegalArgumentException.class, () -> {
				// call under test
				config(file).readApp();
			}).getMessage();

			assertEquals("S3_LAUNCHER_APP_FILE: " + file + " has no S3_LAUNCHER_CLIENT_ID line with a Synapse OAuth"
					+ " client ID (digits)", message);
			assertFalse(message.contains("s3cret"));
		}
	}

	@Test
	public void testReadAppWithSecretMissing() throws Exception {
		Path file = tempDir.resolve("app.env");
		Files.writeString(file, "S3_LAUNCHER_CLIENT_ID=100001\nS3_LAUNCHER_CLIENT_SECRET=\n", UTF_8);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			config(file).readApp();
		}).getMessage();

		assertEquals("S3_LAUNCHER_APP_FILE: " + file + " has no S3_LAUNCHER_CLIENT_SECRET line", message);
	}

	private static LauncherConfig config(Path appFile) {
		return new LauncherConfig("http://backend:8080", 8582, "http://127.0.0.1:8582", "http://s3-gateway:8581",
				"http://127.0.0.1:8580", appFile);
	}
}
