package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * The S3 gateway's STS, as the launcher calls it: {@code AssumeRoleWithWebIdentity} with a run's Synapse token gives
 * the run an S3 key that expires.
 */
public class GatewayStsClient {

	/** The gateway's one role. */
	public static final String ROLE_ARN = "arn:aws:iam::000000000000:role/synapse-gateway";

	static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

	// The gateway's answers for a token or request it will never accept; its others (IDPCommunicationError,
	// InternalFailure) may pass
	private static final Set<String> REFUSALS = Set.of("AccessDenied", "InvalidIdentityToken", "ValidationError",
			"MissingAction", "InvalidAction");

	private final HttpClient http;
	private final URI stsUrl;

	public GatewayStsClient(URI stsUrl, HttpClient http) {
		this.stsUrl = Objects.requireNonNull(stsUrl, "stsUrl");
		this.http = Objects.requireNonNull(http, "http");
	}

	/**
	 * An S3 key for the token, named for the session.
	 *
	 * @param sessionName the token owner's Synapse user name or ID, as the gateway requires
	 * @throws StsException          for the gateway's error answers
	 * @throws UncheckedIOException  when the gateway cannot be reached
	 */
	public S3Key assumeRole(String token, String sessionName, Duration duration) {
		Map<String, String> form = new LinkedHashMap<>();
		form.put("Action", "AssumeRoleWithWebIdentity");
		form.put("Version", "2011-06-15");
		form.put("RoleArn", ROLE_ARN);
		form.put("RoleSessionName", sessionName);
		form.put("WebIdentityToken", token);
		form.put("DurationSeconds", Long.toString(duration.toSeconds()));
		String body = form.entrySet().stream()
				.map(e -> URLEncoder.encode(e.getKey(), UTF_8) + "=" + URLEncoder.encode(e.getValue(), UTF_8))
				.collect(Collectors.joining("&"));
		HttpRequest request = HttpRequest.newBuilder(stsUrl).timeout(REQUEST_TIMEOUT)
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(body, UTF_8)).build();
		HttpResponse<byte[]> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
		} catch (IOException e) {
			throw new UncheckedIOException("The S3 gateway's STS could not be reached", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new UncheckedIOException(new IOException("Interrupted while calling the S3 gateway's STS", e));
		}
		Document answer = parse(response.body());
		if (response.statusCode() != 200) {
			String code = answer == null ? "" : text(answer, "Code");
			String message = answer == null ? "" : text(answer, "Message");
			throw new StsException(response.statusCode(), code.isEmpty() ? "HTTP " + response.statusCode() : code,
					message, REFUSALS.contains(code));
		}
		if (answer == null) {
			throw new StsException(200, "MalformedAnswer", "The gateway's answer is not XML", false);
		}
		String accessKeyId = text(answer, "AccessKeyId");
		String secretAccessKey = text(answer, "SecretAccessKey");
		String expiration = text(answer, "Expiration");
		if (accessKeyId.isEmpty() || secretAccessKey.isEmpty()) {
			throw new StsException(200, "MalformedAnswer", "The gateway's answer has no credentials", false);
		}
		try {
			return new S3Key(accessKeyId, secretAccessKey, Instant.parse(expiration));
		} catch (DateTimeParseException e) {
			throw new StsException(200, "MalformedAnswer", "The gateway's answer has no valid Expiration", false);
		}
	}

	private static Document parse(byte[] body) {
		if (body == null || body.length == 0) {
			return null;
		}
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(true);
			// the gateway's XML has no DTD; refuse one, and with it external entities
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setExpandEntityReferences(false);
			DocumentBuilder builder = factory.newDocumentBuilder();
			// rethrows fatal errors without printing them
			builder.setErrorHandler(new DefaultHandler());
			return builder.parse(new ByteArrayInputStream(body));
		} catch (ParserConfigurationException | SAXException | IOException e) {
			return null;
		}
	}

	private static String text(Document document, String localName) {
		NodeList nodes = document.getElementsByTagNameNS("*", localName);
		return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().strip();
	}

	/** A key the gateway issued: its access key ID, its secret, and when it expires. */
	public record S3Key(String accessKeyId, String secretAccessKey, Instant expiration) {

		public S3Key {
			Objects.requireNonNull(accessKeyId, "accessKeyId");
			Objects.requireNonNull(secretAccessKey, "secretAccessKey");
			Objects.requireNonNull(expiration, "expiration");
		}

		/** Leaves the key out, so that a log line can't leak it. */
		@Override
		public String toString() {
			return "S3Key[expiration=" + expiration + "]";
		}
	}

	/** The gateway answered with an STS error. */
	public static class StsException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final int status;
		private final String code;
		private final boolean refusal;

		StsException(int status, String code, String message, boolean refusal) {
			super(code + ": " + message);
			this.status = status;
			this.code = code;
			this.refusal = refusal;
		}

		public int status() {
			return status;
		}

		public String code() {
			return code;
		}

		/** Whether the gateway refused the token or request for good, rather than failing for now. */
		public boolean isRefusal() {
			return refusal;
		}
	}
}
