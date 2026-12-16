package org.sagebionetworks.identity.broker.aws;

/** What a session may do: the contract's {@code read_only} and {@code read_write}. */
public enum Permission {
	READ_ONLY("read_only"), READ_WRITE("read_write");

	private final String wire;

	Permission(String wire) {
		this.wire = wire;
	}

	public String wire() {
		return wire;
	}

	/** @return the permission, or null when the value is not one of the two */
	public static Permission fromWire(String s) {
		for (Permission p : values()) {
			if (p.wire.equals(s)) {
				return p;
			}
		}
		return null;
	}
}
