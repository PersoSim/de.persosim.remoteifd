package de.persosim.websocket;

import java.security.KeyPair;
import java.security.GeneralSecurityException;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The pairing store of {@code EclipseRemoteIfdConfigManager} without the Eclipse preferences: a host key pair of
 * its own and the paired certificates in memory, compared by their encoding like there.
 */
public class InMemoryRemoteIfdConfig implements RemoteIfdConfigManager {

	private final KeyPair host;
	private final Certificate hostCertificate;
	private final Map<Certificate, String> paired = new LinkedHashMap<>();

	public InMemoryRemoteIfdConfig() throws GeneralSecurityException {
		host = SelfSignedCertificates.rsaKeyPair();
		hostCertificate = SelfSignedCertificates.selfSigned(host, "PersoSim test reader");
	}

	@Override
	public Certificate getHostCertificate() {
		return hostCertificate;
	}

	@Override
	public RSAPrivateKey getHostPrivateKey() {
		return (RSAPrivateKey) host.getPrivate();
	}

	@Override
	public synchronized Map<Certificate, String> getPairedCertificates() {
		return new LinkedHashMap<>(paired);
	}

	@Override
	public synchronized void addPairedCertificate(Certificate certificate) {
		paired.put(certificate, "unknown (until first use)");
	}

	@Override
	public synchronized void deletePairedCertificate(Certificate certificate) {
		paired.remove(certificate);
	}

	@Override
	public synchronized void updateUdNameForCertificate(Certificate certificate, String udName) {
		paired.put(certificate, udName);
	}

	@Override
	public String getName() {
		return "PersoSim test";
	}
}
