package org.sagebionetworks.s3gateway;

import static java.nio.charset.StandardCharsets.US_ASCII;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.sagebionetworks.s3gateway.keys.AesKeyVault;

/**
 * The gateway's settings, from its environment. Each variable is optional; a missing or blank one takes its default.
 *
 * @param synapseEndpoint the backend's address without a trailing slash; the gateway appends /repo/v1 and /file/v1
 * @param port            the S3 port, on all interfaces
 * @param keysPort        the port of POST /keys and GET /health
 * @param masterKeyFile   where the base64 master key is; read by {@link #readMasterKey()}
 * @param allowAnonymous  whether unsigned requests become anonymous Synapse calls
 * @param urlTtlSeconds   how long a download URL Synapse issued is reused, and so how long a revoked token or a
 *                        lost permission can still fetch a file already downloaded; under the URL's own life (900 s)
 * @param allowedApps     the client IDs of the Synapse OAuth apps whose access tokens may become S3 keys; empty for
 *                        personal access tokens only
 */
public record GatewayConfig(String synapseEndpoint, int port, int keysPort, Path masterKeyFile, boolean allowAnonymous,
		long urlTtlSeconds, Set<String> allowedApps) {

	public static final String SYNAPSE_ENDPOINT = "SYNAPSE_ENDPOINT";
	public static final String PORT = "S3_GATEWAY_PORT";
	public static final String KEYS_PORT = "S3_GATEWAY_KEYS_PORT";
	public static final String MASTER_KEY_FILE = "S3_GATEWAY_MASTER_KEY_FILE";
	public static final String ALLOW_ANONYMOUS = "S3_GATEWAY_ALLOW_ANONYMOUS";
	public static final String URL_TTL_SECONDS = "S3_GATEWAY_URL_TTL_SECONDS";
	public static final String ALLOWED_APPS = "S3_GATEWAY_ALLOWED_APPS";

	public static final String DEFAULT_SYNAPSE_ENDPOINT = "http://backend:8080/services-repository-develop-SNAPSHOT";
	public static final int DEFAULT_PORT = 8580;
	public static final int DEFAULT_KEYS_PORT = 8581;
	public static final String DEFAULT_MASTER_KEY_FILE = "/gateway/master.key";
	public static final boolean DEFAULT_ALLOW_ANONYMOUS = true;
	public static final long DEFAULT_URL_TTL_SECONDS = 30;

	private static final int MAX_PORT = 65535;
	private static final Pattern CLIENT_ID = Pattern.compile("[0-9]{1,19}");
	private static final Pattern LIST_SEPARATOR = Pattern.compile("[,\\s]+");

	/**
	 * Reads the settings from the environment.
	 *
	 * @throws IllegalArgumentException naming the variable, for a value that is not valid
	 */
	public static GatewayConfig fromEnvironment(Map<String, String> env) {
		String synapseEndpoint = parseEndpoint(SYNAPSE_ENDPOINT, valueOf(env, SYNAPSE_ENDPOINT, DEFAULT_SYNAPSE_ENDPOINT));
		int port = parsePort(PORT, valueOf(env, PORT, Integer.toString(DEFAULT_PORT)));
		int keysPort = parsePort(KEYS_PORT, valueOf(env, KEYS_PORT, Integer.toString(DEFAULT_KEYS_PORT)));
		if (port != 0 && port == keysPort) {
			throw new IllegalArgumentException(PORT + " and " + KEYS_PORT + " are both " + port + "; they must differ");
		}
		Path masterKeyFile = Path.of(valueOf(env, MASTER_KEY_FILE, DEFAULT_MASTER_KEY_FILE));
		boolean allowAnonymous = parseBoolean(ALLOW_ANONYMOUS,
				valueOf(env, ALLOW_ANONYMOUS, Boolean.toString(DEFAULT_ALLOW_ANONYMOUS)));
		long urlTtlSeconds = parseSeconds(URL_TTL_SECONDS,
				valueOf(env, URL_TTL_SECONDS, Long.toString(DEFAULT_URL_TTL_SECONDS)));
		Set<String> allowedApps = parseClientIds(ALLOWED_APPS, valueOf(env, ALLOWED_APPS, ""));
		return new GatewayConfig(synapseEndpoint, port, keysPort, masterKeyFile, allowAnonymous, urlTtlSeconds,
				allowedApps);
	}

	/**
	 * Reads the master key: base64 (whitespace and line breaks allowed) of at least
	 * {@value AesKeyVault#MIN_MASTER_KEY_BYTES} random bytes.
	 *
	 * @throws IllegalArgumentException when the file is missing or unreadable, is not base64, or holds too few bytes;
	 *                                  the message never includes the key
	 */
	public byte[] readMasterKey() {
		if (!Files.isRegularFile(masterKeyFile)) {
			throw new IllegalArgumentException(MASTER_KEY_FILE + ": there is no file at " + masterKeyFile
					+ "; write the base64 of at least " + AesKeyVault.MIN_MASTER_KEY_BYTES
					+ " random bytes there, e.g. openssl rand -base64 32");
		}
		String encoded;
		try {
			encoded = new String(Files.readAllBytes(masterKeyFile), US_ASCII).replaceAll("\\s", "");
		} catch (IOException e) {
			throw new IllegalArgumentException(MASTER_KEY_FILE + ": cannot read " + masterKeyFile, e);
		}
		byte[] masterKey;
		try {
			masterKey = Base64.getDecoder().decode(encoded);
		} catch (IllegalArgumentException e) {
			// the decoder's message would quote the offending character, which is part of the key
			throw new IllegalArgumentException(MASTER_KEY_FILE + ": " + masterKeyFile + " is not base64");
		}
		if (masterKey.length < AesKeyVault.MIN_MASTER_KEY_BYTES) {
			throw new IllegalArgumentException(MASTER_KEY_FILE + ": " + masterKeyFile + " holds " + masterKey.length
					+ " bytes; the master key must be at least " + AesKeyVault.MIN_MASTER_KEY_BYTES);
		}
		return masterKey;
	}

	/** The variable's value, stripped, or the default when it is missing or blank. */
	public static String valueOf(Map<String, String> env, String name, String defaultValue) {
		String value = env.get(name);
		return value == null || value.isBlank() ? defaultValue : value.strip();
	}

	/**
	 * An http or https URL, without a trailing slash.
	 *
	 * @throws IllegalArgumentException naming the variable, for anything else
	 */
	public static String parseEndpoint(String name, String value) {
		URI uri;
		try {
			uri = new URI(value);
		} catch (URISyntaxException e) {
			throw new IllegalArgumentException(name + ": not a URL: " + value, e);
		}
		String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
		if (!("http".equals(scheme) || "https".equals(scheme)) || uri.getHost() == null) {
			throw new IllegalArgumentException(name + ": not an http or https URL: " + value);
		}
		// the gateway appends /repo/v1 and /file/v1, which a trailing slash would turn into //repo/v1
		return value.replaceAll("/+$", "");
	}

	/**
	 * A port number, 0 to 65535.
	 *
	 * @throws IllegalArgumentException naming the variable, for anything else
	 */
	public static int parsePort(String name, String value) {
		int port;
		try {
			port = Integer.parseInt(value);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + ": not a port number: " + value);
		}
		if (port < 0 || port > MAX_PORT) {
			throw new IllegalArgumentException(name + ": not a port number: " + value);
		}
		return port;
	}

	private static boolean parseBoolean(String name, String value) {
		// strict, since "yes" read as false would turn anonymous access off, or "no" left it on, unnoticed
		return switch (value.toLowerCase(Locale.ROOT)) {
		case "true" -> true;
		case "false" -> false;
		default -> throw new IllegalArgumentException(name + ": must be true or false, was: " + value);
		};
	}

	private static Set<String> parseClientIds(String name, String value) {
		Set<String> ids = new LinkedHashSet<>();
		for (String id : LIST_SEPARATOR.split(value.strip())) {
			if (id.isEmpty()) {
				continue;
			}
			if (!CLIENT_ID.matcher(id).matches()) {
				throw new IllegalArgumentException(name + ": not a Synapse OAuth client ID (digits): " + id);
			}
			ids.add(id);
		}
		return Collections.unmodifiableSet(ids);
	}

	private static long parseSeconds(String name, String value) {
		long seconds;
		try {
			seconds = Long.parseLong(value);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + ": not a whole number of seconds: " + value);
		}
		if (seconds < 1) {
			throw new IllegalArgumentException(name + ": must be 1 or more, was: " + value);
		}
		return seconds;
	}
}
