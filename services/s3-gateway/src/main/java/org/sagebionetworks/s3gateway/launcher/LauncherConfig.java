package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.sagebionetworks.s3gateway.GatewayConfig;

/**
 * The launcher's settings, from its environment. Each variable is optional; a missing or blank one takes its default.
 *
 * @param synapseEndpoint the backend's address without a trailing slash; the launcher appends /auth/v1 and /repo/v1
 * @param port            the port of the launcher's API, on all interfaces
 * @param publicUrl       where browsers and runs reach the launcher, without a trailing slash: Synapse's consent page
 *                        sends the browser back to {@code {publicUrl}/callback}, and runs get keys from
 *                        {@code {publicUrl}/runs/{id}/credentials}
 * @param stsUrl          the gateway's STS endpoint, its keys port
 * @param s3Endpoint      the gateway's S3 endpoint as runs reach it, which the launcher hands them
 * @param appFile         where the launcher's Synapse OAuth app is; read by {@link #readApp()}
 */
public record LauncherConfig(String synapseEndpoint, int port, String publicUrl, String stsUrl, String s3Endpoint,
		Path appFile) {

	public static final String SYNAPSE_ENDPOINT = GatewayConfig.SYNAPSE_ENDPOINT;
	public static final String PORT = "S3_LAUNCHER_PORT";
	public static final String PUBLIC_URL = "S3_LAUNCHER_PUBLIC_URL";
	public static final String STS_URL = "S3_LAUNCHER_STS_URL";
	public static final String S3_ENDPOINT = "S3_LAUNCHER_S3_ENDPOINT";
	public static final String APP_FILE = "S3_LAUNCHER_APP_FILE";

	/** The app file's line with the app's client ID. */
	public static final String CLIENT_ID = "S3_LAUNCHER_CLIENT_ID";
	/** The app file's line with the app's client secret. */
	public static final String CLIENT_SECRET = "S3_LAUNCHER_CLIENT_SECRET";

	public static final int DEFAULT_PORT = 8582;
	public static final String DEFAULT_PUBLIC_URL = "http://127.0.0.1:8582";
	public static final String DEFAULT_STS_URL = "http://s3-gateway:8581";
	public static final String DEFAULT_S3_ENDPOINT = "http://127.0.0.1:8580";
	public static final String DEFAULT_APP_FILE = "/launcher/app.env";

	private static final Pattern CLIENT_ID_FORM = Pattern.compile("[0-9]{1,19}");

	/**
	 * Reads the settings from the environment.
	 *
	 * @throws IllegalArgumentException naming the variable, for a value that is not valid
	 */
	public static LauncherConfig fromEnvironment(Map<String, String> env) {
		String synapseEndpoint = GatewayConfig.parseEndpoint(SYNAPSE_ENDPOINT,
				GatewayConfig.valueOf(env, SYNAPSE_ENDPOINT, GatewayConfig.DEFAULT_SYNAPSE_ENDPOINT));
		int port = GatewayConfig.parsePort(PORT, GatewayConfig.valueOf(env, PORT, Integer.toString(DEFAULT_PORT)));
		String publicUrl = GatewayConfig.parseEndpoint(PUBLIC_URL,
				GatewayConfig.valueOf(env, PUBLIC_URL, DEFAULT_PUBLIC_URL));
		String stsUrl = GatewayConfig.parseEndpoint(STS_URL, GatewayConfig.valueOf(env, STS_URL, DEFAULT_STS_URL));
		String s3Endpoint = GatewayConfig.parseEndpoint(S3_ENDPOINT,
				GatewayConfig.valueOf(env, S3_ENDPOINT, DEFAULT_S3_ENDPOINT));
		Path appFile = Path.of(GatewayConfig.valueOf(env, APP_FILE, DEFAULT_APP_FILE));
		return new LauncherConfig(synapseEndpoint, port, publicUrl, stsUrl, s3Endpoint, appFile);
	}

	/**
	 * Reads the launcher's Synapse OAuth app: {@value #CLIENT_ID}={@code <id>} and {@value #CLIENT_SECRET}=
	 * {@code <secret>} lines; blank lines and lines starting with # are skipped.
	 *
	 * @throws IllegalArgumentException when the file is missing or unreadable, or lacks either line; the message never
	 *                                  includes the secret
	 */
	public OAuthApp readApp() {
		List<String> lines;
		try {
			lines = Files.readAllLines(appFile, UTF_8);
		} catch (IOException e) {
			throw new IllegalArgumentException(APP_FILE + ": cannot read " + appFile
					+ "; it holds the launcher's Synapse OAuth app, " + CLIENT_ID + "=<id> and " + CLIENT_SECRET
					+ "=<secret>", e);
		}
		Map<String, String> values = new HashMap<>();
		for (String line : lines) {
			String stripped = line.strip();
			int equals = stripped.indexOf('=');
			if (stripped.isEmpty() || stripped.startsWith("#") || equals < 0) {
				continue;
			}
			values.put(stripped.substring(0, equals).strip(), stripped.substring(equals + 1).strip());
		}
		String clientId = values.getOrDefault(CLIENT_ID, "");
		String clientSecret = values.getOrDefault(CLIENT_SECRET, "");
		if (!CLIENT_ID_FORM.matcher(clientId).matches()) {
			throw new IllegalArgumentException(APP_FILE + ": " + appFile + " has no " + CLIENT_ID
					+ " line with a Synapse OAuth client ID (digits)");
		}
		if (clientSecret.isEmpty()) {
			throw new IllegalArgumentException(APP_FILE + ": " + appFile + " has no " + CLIENT_SECRET + " line");
		}
		return new OAuthApp(clientId, clientSecret);
	}
}
