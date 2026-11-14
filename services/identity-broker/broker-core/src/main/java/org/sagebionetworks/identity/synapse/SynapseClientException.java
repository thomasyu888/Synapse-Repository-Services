package org.sagebionetworks.identity.synapse;

import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;

/**
 * Synapse answered with a non-2xx status, or could not be reached (status 0). {@link HttpSynapseClient} also records
 * which call failed (e.g. {@code GET /entity/{id}/path}, never a token) and how long it took, so a refusal can say
 * which upstream failed and how: {@link #describe()}.
 */
public class SynapseClientException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final int status;
	private final String errorCode;
	private final String endpoint;
	private final Duration elapsed;

	public SynapseClientException(int status, String reason, String errorCode) {
		this(null, status, reason, errorCode, null, null);
	}

	public SynapseClientException(String reason, Throwable cause) {
		this(null, 0, reason, null, null, cause);
	}

	/**
	 * @param endpoint the call as a template, such as {@code GET /entity/{id}/path}; null when unknown
	 * @param status   the HTTP status, or 0 when Synapse could not be reached
	 * @param elapsed  how long the call took before it failed; null when unknown
	 */
	public SynapseClientException(String endpoint, int status, String reason, String errorCode, Duration elapsed,
			Throwable cause) {
		super(reason, cause);
		this.status = status;
		this.errorCode = errorCode;
		this.endpoint = endpoint;
		this.elapsed = elapsed;
	}

	/** The HTTP status, or 0 when Synapse could not be reached. */
	public int getStatus() {
		return status;
	}

	/** Synapse's {@code errorCode}, when its error body has one (e.g. TWO_FA_REQUIRED). */
	public String getErrorCode() {
		return errorCode;
	}

	/** The call that failed, such as {@code GET /entity/{id}/path}, or null. */
	public String getEndpoint() {
		return endpoint;
	}

	/** How long the call took before it failed, or null. */
	public Duration getElapsed() {
		return elapsed;
	}

	public boolean isUnavailable() {
		return status == 0 || status >= 500;
	}

	/** True when the call gave up waiting for Synapse (the HTTP client's request timeout). */
	public boolean isTimeout() {
		for (Throwable t = getCause(); t != null; t = t.getCause()) {
			if (t instanceof HttpTimeoutException) {
				return true;
			}
		}
		return false;
	}

	/**
	 * @return what failed, for logs and error reasons, e.g. "Synapse GET /entity/{id}/path timed out after 15s",
	 *         "Synapse GET /userProfile answered 503 after 0.2s: Service unavailable" or "Synapse GET /userProfile
	 *         failed after 0s: Connection refused". No token is ever part of it.
	 */
	public String describe() {
		StringBuilder b = new StringBuilder("Synapse");
		if (endpoint != null) {
			b.append(' ').append(endpoint);
		}
		String after = elapsed == null ? "" : " after " + seconds(elapsed);
		if (isTimeout()) {
			b.append(" timed out").append(after);
		} else if (status == 0) {
			b.append(" failed").append(after).append(": ").append(rootMessage());
		} else {
			b.append(" answered ").append(status).append(after);
			if (getMessage() != null) {
				b.append(": ").append(getMessage());
			}
		}
		return b.toString();
	}

	private String rootMessage() {
		Throwable root = this;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		String m = root.getMessage();
		return m == null || m.isBlank() ? root.getClass().getSimpleName() : m;
	}

	/** "15s", "2.1s" or "0s". */
	static String seconds(Duration d) {
		long tenths = Math.round(d.toMillis() / 100.0);
		return tenths % 10 == 0 ? (tenths / 10) + "s" : String.format(Locale.ROOT, "%.1fs", tenths / 10.0);
	}
}
