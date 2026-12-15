package org.sagebionetworks.s3gateway.keys;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;
import org.sagebionetworks.s3gateway.synapse.UserProfileInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.net.httpserver.HttpExchange;

/**
 * STS's {@code AssumeRoleWithWebIdentity}, so that AWS clients get and renew S3 keys themselves from a profile with
 * {@code web_identity_token_file} (a Synapse personal access token), {@link #ROLE_ARN} as {@code role_arn}, and this
 * port as their STS endpoint.
 * <p>
 * It is not AWS's STS and issues no AWS credentials: the keys it answers are this gateway's own, the token sealed with
 * an expiry, as {@code POST /keys} issues them without one. The token must be one Synapse accepts, with no scopes but
 * {@code view} and {@code download}, a personal access token or a listed app's ({@link TokenCheck}), and the session
 * name must be its user's Synapse user name or ID. The session token is empty: most clients then send no
 * {@code x-amz-security-token}, and the S3 endpoint ignores the empty one AWS SDK for Java v2 sends.
 * <p>
 * Requests are AWS query-protocol forms on {@code POST /}; answers and errors are STS's XML.
 */
class WebIdentitySts {

	/** The one role a client may name. Synapse's own permissions are what it grants. */
	static final String ROLE_ARN = "arn:aws:iam::000000000000:role/synapse-gateway";
	static final String ACTION = "AssumeRoleWithWebIdentity";
	static final String VERSION = "2011-06-15";
	static final Duration MIN_DURATION = Duration.ofMinutes(15);
	static final Duration DEFAULT_DURATION = Duration.ofHours(1);
	static final Duration MAX_DURATION = Duration.ofHours(12);

	private static final Logger LOG = LoggerFactory.getLogger(WebIdentitySts.class);
	private static final String XMLNS = "https://sts.amazonaws.com/doc/2011-06-15/";
	private static final String ASSUMED_ROLE_ARN_PREFIX = "arn:aws:sts::000000000000:assumed-role/synapse-gateway/";
	private static final Set<String> PARAMETERS = Set.of("Action", "Version", "RoleArn", "RoleSessionName",
			"WebIdentityToken", "DurationSeconds");
	// STS's own limits on these two parameters
	private static final Pattern SESSION_NAME = Pattern.compile("[\\w+=,.@-]{2,64}");
	private static final int MIN_TOKEN_LENGTH = 4;
	private static final int MAX_TOKEN_LENGTH = 20000;
	// a form with a token at STS's limit fits several times over
	private static final int MAX_BODY_BYTES = 64 * 1024;
	// what an error message may repeat of the request: printable ASCII, so nothing it echoes breaks the XML
	private static final Pattern ECHOABLE = Pattern.compile("[\\x20-\\x7e]{1,128}");

	private final KeyVault vault;
	private final SynapseApi api;
	private final TokenCheck tokenCheck;
	private final Clock clock;

	WebIdentitySts(KeyVault vault, SynapseApi api, TokenCheck tokenCheck, Clock clock) {
		this.vault = vault;
		this.api = api;
		this.tokenCheck = tokenCheck;
		this.clock = clock;
	}

	/** Answers one request to {@code /}. */
	void handle(HttpExchange exchange) throws IOException {
		String requestId = UUID.randomUUID().toString();
		try {
			if (!"POST".equals(exchange.getRequestMethod())) {
				// A query string would put the token in every access log on its way
				exchange.getResponseHeaders().set("Allow", "POST");
				throw new StsError(405, "InvalidAction", "Send STS requests as POST /, the parameters in a form body");
			}
			Map<String, String> params = form(exchange.getRequestBody());
			sendXml(exchange, 200, assumeRole(params, requestId));
		} catch (StsError e) {
			sendXml(exchange, e.status, errorXml(e, requestId));
		} catch (RuntimeException e) {
			LOG.error("STS request {} failed", requestId, e);
			if (exchange.getResponseCode() == -1) {
				StsError failure = new StsError(500, "InternalFailure", "The gateway could not issue a key");
				sendXml(exchange, 500, errorXml(failure, requestId));
			}
		}
	}

	private String assumeRole(Map<String, String> params, String requestId) {
		String action = params.get("Action");
		if (action == null) {
			throw new StsError(400, "MissingAction", "Missing Action");
		}
		String version = params.get("Version");
		if (!ACTION.equals(action) || !VERSION.equals(version)) {
			throw new StsError(400, "InvalidAction", "Could not find operation " + echo(action) + " for version "
					+ echo(version) + ": this endpoint answers " + ACTION + " of version " + VERSION + " only");
		}
		for (String name : params.keySet()) {
			if (!PARAMETERS.contains(name)) {
				// Policy and PolicyArns among them: ignoring a session policy would issue other keys than were
				// asked for
				throw new StsError(400, "ValidationError", "Unsupported parameter: " + echo(name)
						+ ". Synapse's own permissions limit these keys; no session policy narrows them");
			}
		}
		String roleArn = required(params, "RoleArn", "roleArn");
		String sessionName = required(params, "RoleSessionName", "roleSessionName");
		// A token file usually ends in a newline (echo, most editors), and AWS clients send the file as it is. A
		// Synapse token has no whitespace in it, so what surrounds it is not part of it.
		String token = required(params, "WebIdentityToken", "webIdentityToken").strip();
		if (!SESSION_NAME.matcher(sessionName).matches()) {
			throw new StsError(400, "ValidationError", "Value at 'roleSessionName' failed to satisfy constraint:"
					+ " Member must be 2 to 64 characters of [\\w+=,.@-]");
		}
		if (token.length() < MIN_TOKEN_LENGTH || token.length() > MAX_TOKEN_LENGTH) {
			throw new StsError(400, "ValidationError", "Value at 'webIdentityToken' failed to satisfy constraint:"
					+ " Member must have length between " + MIN_TOKEN_LENGTH + " and " + MAX_TOKEN_LENGTH);
		}
		Duration duration = duration(params.get("DurationSeconds"));
		if (!ROLE_ARN.equals(roleArn)) {
			throw new StsError(403, "AccessDenied", "Not authorized to perform sts:" + ACTION + " on " + echo(roleArn)
					+ ": this gateway has one role, " + ROLE_ARN + ", and what it grants is what Synapse lets you do");
		}

		UserProfileInfo profile = verify(token);
		Optional<String> refusal = tokenCheck.refusal(token);
		if (refusal.isPresent()) {
			throw new StsError(403, "AccessDenied", refusal.get());
		}
		requireOwnSessionName(sessionName, profile);
		Instant expiresAt = clock.instant().plus(duration).truncatedTo(ChronoUnit.SECONDS);
		KeyVault.IssuedKey key = vault.issue(token, expiresAt);
		LOG.info("Issued an S3 key until {} to {} ({}), session {}", expiresAt, profile.userName(), profile.ownerId(),
				sessionName);
		return successXml(key, expiresAt, profile, sessionName, requestId);
	}

	// Synapse decides whether the token is good. STS names a token its identity provider refuses
	// InvalidIdentityToken, and one it cannot check IDPCommunicationError; AWS clients retry both a few times.
	private UserProfileInfo verify(String token) {
		try {
			return api.getMyProfile(token);
		} catch (SynapseApiException e) {
			if (e.isUnauthorized() || e.isForbidden()) {
				String reason = e.getReason() != null ? e.getReason() : "HTTP " + e.getStatusCode();
				throw new StsError(400, "InvalidIdentityToken", "Synapse refused the token: " + reason);
			}
			LOG.warn("Synapse answered {} to GET /userProfile: {}", e.getStatusCode(), e.getReason());
			throw new StsError(400, "IDPCommunicationError",
					"Synapse answered " + e.getStatusCode() + ": " + e.getReason());
		} catch (RuntimeException e) {
			LOG.warn("Synapse could not be reached for GET /userProfile", e);
			throw new StsError(400, "IDPCommunicationError", "Synapse could not be reached");
		}
	}

	// The AWS CLI caches these keys on disk by role and session name, not by token, and leaves out the session name it
	// makes up when the profile sets none. With one role here, every profile on a machine would then share the first
	// one's key, and act in Synapse as that user. A session name that must be the user's own keeps each user's keys
	// apart, and makes a profile with another user's name fail rather than act as them.
	private static void requireOwnSessionName(String sessionName, UserProfileInfo profile) {
		if (sessionName.equalsIgnoreCase(profile.userName()) || sessionName.equals(profile.ownerId())) {
			return;
		}
		throw new StsError(400, "ValidationError", "RoleSessionName must be your Synapse user name, "
				+ profile.userName() + ", or ID, " + profile.ownerId() + ": add role_session_name = "
				+ profile.userName() + " to the AWS profile, so that AWS clients keep each user's keys apart");
	}

	private static String required(Map<String, String> params, String name, String member) {
		String value = params.get(name);
		if (value == null || value.isEmpty()) {
			throw new StsError(400, "ValidationError", "1 validation error detected: Value null at '" + member
					+ "' failed to satisfy constraint: Member must not be null");
		}
		return value;
	}

	private static Duration duration(String seconds) {
		if (seconds == null) {
			return DEFAULT_DURATION;
		}
		long value;
		try {
			value = Long.parseLong(seconds);
		} catch (NumberFormatException e) {
			throw new StsError(400, "ValidationError", "DurationSeconds must be a whole number of seconds");
		}
		if (value < MIN_DURATION.toSeconds()) {
			throw new StsError(400, "ValidationError", "Value at 'durationSeconds' failed to satisfy constraint:"
					+ " Member must have value greater than or equal to " + MIN_DURATION.toSeconds());
		}
		if (value > MAX_DURATION.toSeconds()) {
			throw new StsError(400, "ValidationError", "The requested DurationSeconds exceeds the MaxSessionDuration"
					+ " set for this role (" + MAX_DURATION.toSeconds() + " seconds)");
		}
		return Duration.ofSeconds(value);
	}

	/** The form's parameters. Each may appear once. */
	static Map<String, String> form(InputStream body) throws IOException {
		byte[] bytes = body.readNBytes(MAX_BODY_BYTES + 1);
		if (bytes.length > MAX_BODY_BYTES) {
			throw new StsError(400, "ValidationError", "The request body is larger than " + MAX_BODY_BYTES + " bytes");
		}
		Map<String, String> params = new HashMap<>();
		String text = new String(bytes, UTF_8);
		for (String pair : text.isEmpty() ? new String[0] : text.split("&")) {
			if (pair.isEmpty()) {
				continue;
			}
			int equals = pair.indexOf('=');
			String name;
			String value;
			try {
				name = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), UTF_8);
				value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), UTF_8);
			} catch (IllegalArgumentException e) {
				throw new StsError(400, "ValidationError", "The form body is not URL-encoded");
			}
			if (params.putIfAbsent(name, value) != null) {
				throw new StsError(400, "ValidationError", "The parameter " + echo(name) + " appears more than once");
			}
		}
		return params;
	}

	// The temporary credentials' shape, with an empty SessionToken (see the class comment)
	private static String successXml(KeyVault.IssuedKey key, Instant expiresAt, UserProfileInfo profile,
			String sessionName, String requestId) {
		return "<" + ACTION + "Response xmlns=\"" + XMLNS + "\">"
				+ "<" + ACTION + "Result>"
				+ "<Credentials>"
				+ element("AccessKeyId", key.accessKeyId())
				+ element("SecretAccessKey", key.secretAccessKey())
				+ "<SessionToken></SessionToken>"
				+ element("Expiration", DateTimeFormatter.ISO_INSTANT.format(expiresAt))
				+ "</Credentials>"
				+ element("SubjectFromWebIdentityToken", profile.ownerId())
				+ "<AssumedRoleUser>"
				+ element("Arn", ASSUMED_ROLE_ARN_PREFIX + sessionName)
				+ element("AssumedRoleId", "synapse-" + profile.ownerId() + ":" + sessionName)
				+ "</AssumedRoleUser>"
				+ element("Provider", "synapse")
				+ "</" + ACTION + "Result>"
				+ "<ResponseMetadata>" + element("RequestId", requestId) + "</ResponseMetadata>"
				+ "</" + ACTION + "Response>";
	}

	private static String errorXml(StsError e, String requestId) {
		return "<ErrorResponse xmlns=\"" + XMLNS + "\">"
				+ "<Error>"
				+ element("Type", e.status >= 500 ? "Receiver" : "Sender")
				+ element("Code", e.code)
				+ element("Message", e.getMessage())
				+ "</Error>"
				+ element("RequestId", requestId)
				+ "</ErrorResponse>";
	}

	private static String element(String name, String text) {
		return "<" + name + ">" + escape(text) + "</" + name + ">";
	}

	/** The text as XML character data; control characters, which XML 1.0 cannot hold, are left out. */
	static String escape(String text) {
		StringBuilder escaped = new StringBuilder(text.length());
		for (char c : text.toCharArray()) {
			switch (c) {
			case '&' -> escaped.append("&amp;");
			case '<' -> escaped.append("&lt;");
			case '>' -> escaped.append("&gt;");
			case '"' -> escaped.append("&quot;");
			case '\'' -> escaped.append("&apos;");
			default -> {
				if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
					escaped.append(c);
				}
			}
			}
		}
		return escaped.toString();
	}

	// A value from the request, repeated in an error only when it is short printable ASCII
	private static String echo(String value) {
		return value != null && ECHOABLE.matcher(value).matches() ? value : "(not shown)";
	}

	private static void sendXml(HttpExchange exchange, int status, String xml) throws IOException {
		byte[] bytes = xml.getBytes(UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "text/xml");
		// a success holds a secret: keep it out of every cache on the way
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

	/** An STS error: its HTTP status, code and message. */
	static final class StsError extends RuntimeException {
		private static final long serialVersionUID = 1L;
		final int status;
		final String code;

		StsError(int status, String code, String message) {
			super(message);
			this.status = status;
			this.code = code;
		}
	}
}
