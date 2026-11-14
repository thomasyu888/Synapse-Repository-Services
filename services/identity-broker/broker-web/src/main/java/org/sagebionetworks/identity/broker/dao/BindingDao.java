package org.sagebionetworks.identity.broker.dao;

import java.util.Optional;

public interface BindingDao {

	Optional<Binding> findByLoginSub(String loginSub);

	Optional<Binding> findBySynapseUserId(String synapseUserId);

	/**
	 * @throws org.springframework.dao.DuplicateKeyException when either side is already bound
	 */
	void create(Binding binding);
}
