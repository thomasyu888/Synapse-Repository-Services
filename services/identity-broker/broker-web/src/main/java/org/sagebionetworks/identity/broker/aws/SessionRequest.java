package org.sagebionetworks.identity.broker.aws;

import java.util.regex.Pattern;

/**
 * One AssumeRole call. {@code externalId} is set only for a partner role. {@code loginSub} is the login service's
 * user id (the Cognito {@code sub}, the Keycloak user id, or a pipeline service account's id): the session's name and
 * its {@code synapseLoginSub} tag carry it, so AWS's own records (CloudTrail) name the login-service user without the
 * broker's audit log.
 */
public record SessionRequest(String roleArn, String externalId, String userId, String projectId, String loginSub,
		String sessionPolicy, int durationSeconds) {

	/** The audit row's code when the session's name leaves the loginSub out (too long, or characters STS refuses). */
	public static final String LOGIN_SUB_NOT_IN_SESSION_NAME = "LOGIN_SUB_NOT_IN_SESSION_NAME";
	/** The audit row's code when the session has no {@code synapseLoginSub} tag (characters STS refuses in a tag). */
	public static final String LOGIN_SUB_NOT_TAGGED = "LOGIN_SUB_NOT_TAGGED";
	/** The audit row's code when the loginSub is in neither. */
	public static final String LOGIN_SUB_NOT_IN_SESSION_NAME_OR_TAG = "LOGIN_SUB_NOT_IN_SESSION_NAME_OR_TAG";

	/** STS's RoleSessionName: 2 to 64 characters of {@code [\w+=,.@-]}, where {@code \w} is ASCII. */
	private static final Pattern SESSION_NAME = Pattern.compile("[A-Za-z0-9_+=,.@-]{2,64}");
	/** STS's session tag value: up to 256 letters, digits and spaces, and {@code _ . : / = + - @}. */
	private static final Pattern TAG_VALUE = Pattern.compile("[\\p{L}\\p{Z}\\p{N}_.:/=+\\-@]{1,256}");

	/** {@code u{userId}-p{projectId}}, the name without the login-service user. */
	public String baseSessionName() {
		return "u" + userId + "-p" + projectId;
	}

	/**
	 * {@code u{userId}-p{projectId}-{loginSub}}: about 54 characters with a 36-character UUID. Falls back to
	 * {@link #baseSessionName()} when that would be longer than 64 characters, or the loginSub has characters outside
	 * {@code [\w+=,.@-]} ({@link #loginSubInSessionName()}).
	 */
	public String roleSessionName() {
		return loginSubInSessionName() ? baseSessionName() + "-" + loginSub : baseSessionName();
	}

	public boolean loginSubInSessionName() {
		return loginSub != null && SESSION_NAME.matcher(baseSessionName() + "-" + loginSub).matches();
	}

	/** True when the session carries the tag {@code synapseLoginSub={loginSub}}: a value STS accepts. */
	public boolean loginSubTagged() {
		return loginSub != null && TAG_VALUE.matcher(loginSub).matches();
	}

	/**
	 * @return null when the session's name and its tag both carry the loginSub, else which one leaves it out, for the
	 *         audit row's code
	 */
	public String loginSubFallback() {
		boolean named = loginSubInSessionName(), tagged = loginSubTagged();
		if (named && tagged) {
			return null;
		}
		return named ? LOGIN_SUB_NOT_TAGGED : tagged ? LOGIN_SUB_NOT_IN_SESSION_NAME : LOGIN_SUB_NOT_IN_SESSION_NAME_OR_TAG;
	}

	/** {@code synapse-{userId}} */
	public String sourceIdentity() {
		return "synapse-" + userId;
	}
}
