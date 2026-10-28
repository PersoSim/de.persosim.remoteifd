package de.persosim.websocket;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.util.concurrent.atomic.AtomicInteger;

import org.bouncycastle.crypto.params.AsymmetricKeyParameter;
import org.bouncycastle.tls.BasicTlsPSKIdentity;
import org.bouncycastle.tls.CertificateRequest;
import org.bouncycastle.tls.CipherSuite;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.DefaultTlsKeyExchangeFactory;
import org.bouncycastle.tls.HashAlgorithm;
import org.bouncycastle.tls.PSKTlsClient;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.SignatureAlgorithm;
import org.bouncycastle.tls.SignatureAndHashAlgorithm;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientContext;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsCredentials;
import org.bouncycastle.tls.TlsDHGroupVerifier;
import org.bouncycastle.tls.TlsKeyExchange;
import org.bouncycastle.tls.TlsKeyExchangeFactory;
import org.bouncycastle.tls.TlsPSKIdentity;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.crypto.TlsCryptoParameters;
import org.bouncycastle.tls.crypto.impl.bc.BcDefaultTlsCredentialedSigner;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

/**
 * A phone as the remote IFD sees it: it pairs the way the AusweisApp does (TLS 1.2,
 * {@code TLS_RSA_PSK_WITH_AES_256_CBC_SHA} with the pairing PIN as the PSK, plus its own certificate) and
 * afterwards opens sessions with that certificate. Only the TLS handshake is done, no session messages.
 */
public class RemoteIfdPhone {

	private static final int TIMEOUT_MS = 10_000;

	private final KeyPair keys;
	private final Certificate certificate;

	private static final AtomicInteger NUMBER = new AtomicInteger();

	public RemoteIfdPhone() throws GeneralSecurityException {
		keys = SelfSignedCertificates.rsaKeyPair();
		certificate = SelfSignedCertificates.selfSigned(keys, "Phone " + NUMBER.incrementAndGet());
	}

	/** @return the certificate the pairing stores */
	public Certificate getCertificate() {
		return certificate;
	}

	/**
	 * Pairs with the pairing server on the given port and closes the connection again.
	 *
	 * @return {@code true} if the handshake succeeded
	 */
	public boolean pair(int port, String pin) {
		try (Socket socket = new Socket("127.0.0.1", port)) {
			socket.setSoTimeout(TIMEOUT_MS);
			BcTlsCrypto crypto = new BcTlsCrypto(new SecureRandom());
			TlsClientProtocol protocol = new TlsClientProtocol(socket.getInputStream(), socket.getOutputStream());
			protocol.connect(new PSKTlsClient(crypto,
					new BasicTlsPSKIdentity("phone", pin.getBytes(StandardCharsets.US_ASCII))) {
				@Override
				public int[] getCipherSuites() {
					return new int[] { CipherSuite.TLS_RSA_PSK_WITH_AES_256_CBC_SHA };
				}

				@Override
				protected ProtocolVersion[] getSupportedVersions() {
					return ProtocolVersion.TLSv12.only();
				}

				/** The server asks for a certificate within RSA_PSK, which BC's own PSK exchange refuses. */
				@Override
				public TlsKeyExchangeFactory getKeyExchangeFactory() {
					return new DefaultTlsKeyExchangeFactory() {
						@Override
						public TlsKeyExchange createPSKKeyExchangeClient(int keyExchange, TlsPSKIdentity identity,
								TlsDHGroupVerifier verifier) {
							return new GTTlsPSKKeyExchange(keyExchange, identity, verifier) {
								@Override
								public void processClientCredentials(TlsCredentials credentials) {
									// the certificate is proven by the CertificateVerify message alone
								}
							};
						}
					};
				}

				@Override
				public TlsAuthentication getAuthentication() {
					return authentication(context, crypto);
				}
			});
			closeQuietly(protocol);
			return true;
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Opens a session with the session server on the given port and leaves it open.
	 *
	 * @return the connected socket, or {@code null} if the server refused the handshake
	 */
	public Socket openSession(int port) {
		Socket socket = null;
		try {
			socket = new Socket("127.0.0.1", port);
			socket.setSoTimeout(TIMEOUT_MS);
			BcTlsCrypto crypto = new BcTlsCrypto(new SecureRandom());
			TlsClientProtocol protocol = new TlsClientProtocol(socket.getInputStream(), socket.getOutputStream());
			protocol.connect(new DefaultTlsClient(crypto) {
				@Override
				protected ProtocolVersion[] getSupportedVersions() {
					return ProtocolVersion.TLSv12.only();
				}

				@Override
				public TlsAuthentication getAuthentication() {
					return authentication(context, crypto);
				}
			});
			return socket;
		} catch (IOException e) {
			closeQuietly(socket);
			return null;
		}
	}

	/** @return {@code true} if a session could be opened on the given port (it is closed again right away) */
	public boolean canOpenSession(int port) {
		Socket socket = openSession(port);
		closeQuietly(socket);
		return socket != null;
	}

	private TlsAuthentication authentication(TlsClientContext context, BcTlsCrypto crypto) {
		return new TlsAuthentication() {
			@Override
			public void notifyServerCertificate(TlsServerCertificate serverCertificate) {
				// The phone learns the reader's certificate at pairing. Checking it is not the subject here.
			}

			@Override
			public TlsCredentials getClientCredentials(CertificateRequest request) {
				AsymmetricKeyParameter key = CertificateConverter
						.fromJavaKeyToBcAsymetricKeyParameter((RSAPrivateKey) keys.getPrivate());
				return new BcDefaultTlsCredentialedSigner(new TlsCryptoParameters(context), crypto, key,
						CertificateConverter.fromJavaCertificateToBcTlsCertificate(certificate),
						new SignatureAndHashAlgorithm(HashAlgorithm.sha256, SignatureAlgorithm.rsa));
			}
		};
	}

	private static void closeQuietly(TlsClientProtocol protocol) {
		try {
			protocol.close();
		} catch (IOException e) {
			// the pairing is done, and the server may already have closed its side
		}
	}

	private static void closeQuietly(Socket socket) {
		if (socket == null) {
			return;
		}
		try {
			socket.close();
		} catch (IOException e) {
			// nothing left to clean up
		}
	}
}
