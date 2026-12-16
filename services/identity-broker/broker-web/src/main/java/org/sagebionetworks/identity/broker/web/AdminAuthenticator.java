package org.sagebionetworks.identity.broker.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import org.sagebionetworks.identity.broker.service.BrokerException;

/** HTTP basic {@code broker-admin:<BROKER_ADMIN_PASSWORD>}, compared in constant time. */
public class AdminAuthenticator {

	public static final String ADMIN_USER = "broker-admin";

	private final byte[] expected;

	public AdminAuthenticator(String adminPassword) {
		this.expected = ("Basic " + Base64.getEncoder()
				.encodeToString((ADMIN_USER + ":" + adminPassword).getBytes(StandardCharsets.UTF_8)))
				.getBytes(StandardCharsets.UTF_8);
	}

	public void require(String authorization) {
		byte[] given = authorization == null ? new byte[0] : authorization.trim().getBytes(StandardCharsets.UTF_8);
		if (!MessageDigest.isEqual(expected, given)) {
			throw new BrokerException(401, BrokerException.UNAUTHORIZED, "broker-admin credentials required");
		}
	}
}
