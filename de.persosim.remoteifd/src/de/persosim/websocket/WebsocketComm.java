package de.persosim.websocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;
import org.globaltester.cryptoprovider.Crypto;
import org.globaltester.logging.BasicLogger;
import org.globaltester.logging.tags.LogLevel;
import org.globaltester.logging.tags.LogTag;

import de.persosim.driver.connector.IfdComm;
import de.persosim.driver.connector.pcsc.PcscListener;
import de.persosim.simulator.log.PersoSimLogTags;
import de.persosim.simulator.preferences.PersoSimPreferenceManager;
import de.persosim.simulator.preferences.PreferenceConstants;
import de.persosim.simulator.utils.HexString;

public class WebsocketComm implements IfdComm, Runnable {
	private static WebsocketComm instance;

	public static final String NAME = PreferenceConstants.PREF_COMM_TYPE_WEBSOCKET;
	private volatile boolean running = false;
	private String pairingCode;
	/**
	 * The caller's list ({@link #setListeners(List)}), not copied: a listener registered later
	 * ({@code IfdConnectorImpl.addListener} adds to this very list) has to be seen here, otherwise a PCSC call is
	 * answered with {@code IFD_NOT_SUPPORTED}. Written by the thread that equips this comm and read by the one that
	 * accepts a connection.
	 */
	private final AtomicReference<List<PcscListener>> listeners = new AtomicReference<>();
	private Thread serverThread;
	/** The connection that is running right now, so {@link #stop()} can end it cleanly; {@code null} if none. */
	private final AtomicReference<WebSocketProtocol> currentWebSocket = new AtomicReference<>();
	/** Set while the server thread runs and cleared when it ends, so the same comm can be started again. */
	private final AtomicReference<ServerSocket> serverSocket = new AtomicReference<>();
	private final AtomicReference<Socket> client = new AtomicReference<>();
	private RemoteIfdConfigManager remoteIfdConfig;
	private HandshakeResultListener handshakeResultListener;
	private Thread announcer;

	public static final String REMOTE_IFD_CERT_OR_HASH = "REMOTE_IFD_CERT_OR_HASH";
	public static final String REMOTE_IFD_CERT = "CERT";
	public static final String REMOTE_IFD_HASH = "HASH"; // default
	private String remoteIfdCertOrHash = REMOTE_IFD_HASH;
	private static boolean haveToCreateNewInstance = false;

	private WebsocketComm(String pairingCode, RemoteIfdConfigManager remoteIfdConfig,
			HandshakeResultListener handshakeResultListener) {
		this.pairingCode = pairingCode;
		this.remoteIfdConfig = remoteIfdConfig;
		this.handshakeResultListener = handshakeResultListener;
		getConfigCertOrHash();
	}

	/**
	 * Returns the application's comm, creating it where necessary.
	 * <p>
	 * A pairing ({@code pairingCode != null}, together with {@link #setHaveToCreateNewInstance(boolean)
	 * setHaveToCreateNewInstance(true)}) replaces the current instance and stops it if it runs. A request for a
	 * session ({@code pairingCode == null}) never gets that pairing instance back: it would announce itself as
	 * a pairing server, pair with the old PIN and end after one connection. Such a request therefore gets a new
	 * session instance. The pairing instance is left alone, since whoever started the pairing still holds it
	 * and stops it.
	 *
	 * @param pairingCode the pairing PIN, or {@code null} for a normal session
	 */
	public static WebsocketComm getInstance(String pairingCode, RemoteIfdConfigManager remoteIfdConfig,
			HandshakeResultListener handshakeResultListener) {
		synchronized (WebsocketComm.class) {
			if (instance == null) {
				instance = new WebsocketComm(pairingCode, remoteIfdConfig, handshakeResultListener);
			} else if (haveToCreateNewInstance) {
				if (instance.isRunning())
					instance.stop();
				instance = new WebsocketComm(pairingCode, remoteIfdConfig, handshakeResultListener);
				setHaveToCreateNewInstance(false);
			} else if (pairingCode == null && instance.isPairing()) {
				instance = new WebsocketComm(null, remoteIfdConfig, handshakeResultListener);
			}
			return instance;
		}
	}

	/** @return {@code true} if this comm pairs a device, {@code false} if it serves sessions */
	public boolean isPairing() {
		return pairingCode != null;
	}

	/** @return the port the server listens on while it runs, -1 otherwise */
	public int getLocalPort() {
		ServerSocket socket = serverSocket.get();
		return socket == null || socket.isClosed() ? -1 : socket.getLocalPort();
	}

	public static void setHaveToCreateNewInstance(boolean haveToCreateNewInstance) {
		synchronized (WebsocketComm.class) {
			WebsocketComm.haveToCreateNewInstance = haveToCreateNewInstance;
		}
	}

	private void getConfigCertOrHash() {
		remoteIfdCertOrHash = PersoSimPreferenceManager.getPreference(REMOTE_IFD_CERT_OR_HASH);
		if (remoteIfdCertOrHash == null) {
			remoteIfdCertOrHash = REMOTE_IFD_HASH;
			PersoSimPreferenceManager.storePreference(REMOTE_IFD_CERT_OR_HASH, remoteIfdCertOrHash);
		}
	}

	@Override
	public void start() {
		serverThread = new Thread(this, "WebsocketComm-ServerThread");
		running = true;
		serverThread.start();
	}

	@Override
	public void stop() {
		BasicLogger.log("WebsocketComm stopping", LogLevel.DEBUG,
				new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		running = false;
		// First tell the running connection that it is over, then close the socket underneath it: otherwise
		// its card-status polling thread writes into a dead channel and reports that as a failure (a pairing
		// session closes right after it succeeded, so that was one error line per successful pairing).
		WebSocketProtocol websocket = currentWebSocket.get();
		if (websocket != null) {
			websocket.shutdown();
		}
		if (serverThread != null) {
			serverThread.interrupt();
		}
		if (announcer != null) {
			announcer.interrupt();
			announcer = null;
		}
		try {
			Socket clientSocket = client.getAndSet(null);
			if (clientSocket != null) {
				clientSocket.close();
			}
		} catch (IOException e) {
			BasicLogger.logException("Exception during closing of the websocket client socket", e, LogLevel.WARN,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		}
		try {
			ServerSocket socket = serverSocket.getAndSet(null);
			if (socket != null) {
				socket.close();
			}
		} catch (IOException e) {
			BasicLogger.logException("Exception during closing of the websocket comm server socket", e, LogLevel.WARN,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		}
		try {
			if (serverThread != null) {
				serverThread.join();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		BasicLogger.log("WebsocketComm has been stopped", LogLevel.DEBUG,
				new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	@Override
	public void setListeners(List<PcscListener> listeners) {
		this.listeners.set(listeners);
	}

	@Override
	public void run() {
		try {
			String id = encodeCertificate(remoteIfdConfig.getHostCertificate());

			if (serverSocket.get() != null) {
				throw new IllegalStateException(
						"Server socket should be null at this point, probably not stopped correctly before resetting");
			}

			announcer = null;
			try (ServerSocket serverSock = new ServerSocket(0)) {
				serverSocket.set(serverSock);

				while (!Thread.interrupted() && running) {
					BasicLogger.log("Local server port: " + serverSock.getLocalPort(), LogLevel.DEBUG,
							new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));

					Thread announcerThread = new Thread(new Announcer(new DefaultAnnouncementMessageBuilder(
							remoteIfdConfig.getName(), id, serverSock.getLocalPort(), pairingCode != null)),
							"WebsocketComm-Announcer");
					announcer = announcerThread;
					announcerThread.start();

					try (Socket clientSock = serverSock.accept()) {
						client.set(clientSock);

						announcerThread.interrupt();
						announcer = null;

						serveConnection();

						notifyListenersConnectionClosed();
					} finally {
						client.set(null);
					}

					if (pairingCode != null) {
						// A pairing serves exactly one connection.
						break;
					}
				}
			}
		} catch (SocketException e) {
			BasicLogger.log("java.net.SocketException: " + e.getMessage(), LogLevel.TRACE,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		} catch (IOException | CertificateEncodingException | NoSuchAlgorithmException e) {
			BasicLogger.logException(e.getMessage(), e, LogLevel.WARN,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		} finally {
			running = false;
			if (announcer != null) {
				announcer.interrupt();
				announcer = null;
			}
			// The socket is closed by now. Forgetting it is what lets this comm be started again. A pairing ends
			// here without stop(), and a socket left in the field would make the next start() fail with an
			// IllegalStateException in the server thread.
			serverSocket.set(null);
			client.set(null);
		}
	}

	private String encodeCertificate(Certificate hostCertificate)
			throws CertificateEncodingException, NoSuchAlgorithmException, IOException {
		if (REMOTE_IFD_HASH.equals(remoteIfdCertOrHash)) {
			MessageDigest messageDigest = MessageDigest.getInstance("SHA256", Crypto.getCryptoProvider());
			byte[] hash = messageDigest.digest(hostCertificate.getEncoded());
			String hashAsString = HexString.encode(hash).toLowerCase(); // Lowercase required for AusweisApp
			BasicLogger.log("Remote IFD SHA256 hash of certificate: " + hashAsString, LogLevel.TRACE,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
			return hashAsString;
		} else {
			PemObject pemObjectCert = new PemObject("CERTIFICATE", hostCertificate.getEncoded());
			StringWriter stringWriterCert = new StringWriter();
			try (PemWriter pemWriterCert = new PemWriter(stringWriterCert)) {
				pemWriterCert.writeObject(pemObjectCert);
			}
			String certificate = stringWriterCert.toString();
			BasicLogger.log("Remote IFD certificate: " + certificate, LogLevel.TRACE,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
			return certificate;
		}
	}

	/**
	 * Serves the accepted connection: the TLS handshake, then the WebSocket session. A connection that ends
	 * unexpectedly (a peer closing after the TLS handshake but before the WebSocket upgrade, a dropped network)
	 * surfaces as a {@link RuntimeException} from the handshake handler. It ends this connection only. If it
	 * propagated, it would end the server thread, and the reader would accept no connection until it is started
	 * again.
	 */
	private void serveConnection() {
		boolean reported = false;
		try {
			TlsHandshaker handshaker = getHandshaker();

			boolean handshakeResult = handshaker.performHandshake();

			notifyListeners(handshakeResult);
			reported = true;

			if (handshakeResult) {
				handleWebSocketCommunication(handshaker);
			}
		} catch (RuntimeException e) {
			if (running) {
				BasicLogger.logException("The connection ended unexpectedly: " + e.getMessage(), e, LogLevel.WARN,
						new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
			}
			if (!reported) {
				notifyListeners(false);
			}
		}
	}

	private void handleWebSocketCommunication(TlsHandshaker handshaker) {
		WebSocketProtocol websocket = getWebSocketProtocol(handshaker);
		// Remembered while it runs, so stop() can tell it that this connection is over (see stop()).
		currentWebSocket.set(websocket);
		try {
			websocket.handleConnection();
		}
		finally {
			currentWebSocket.set(null);
			handshaker.closeConnection();
		}
	}

	private WebSocketProtocol getWebSocketProtocol(TlsHandshaker handshaker) {
		InputStream inputStream = handshaker.getInputStream();
		OutputStream outputStream = handshaker.getOutputStream();
		DefaultMessageHandler messageHandler = new DefaultMessageHandler(listeners.get(), remoteIfdConfig,
				handshaker.getClientCertificate());
		DefaultHandshakeHandler handshakeHandler = new DefaultHandshakeHandler(outputStream,
				new InputStreamReader(inputStream));
		return new WebSocketProtocol(inputStream, outputStream, messageHandler, handshakeHandler);
	}

	private void notifyListenersConnectionClosed() {
		if (handshakeResultListener != null) {
			handshakeResultListener.onConnectionClosed();
		}
	}

	private void notifyListeners(boolean handshakeResult) {
		if (handshakeResultListener != null) {
			handshakeResultListener.onHandshakeFinished(handshakeResult);
		}
	}

	private TlsHandshaker getHandshaker() {
		if (pairingCode != null) {
			return new PairingServer(pairingCode, remoteIfdConfig, client.get());
		} else {
			return new DefaultHandshaker(remoteIfdConfig, client.get());
		}
	}

	@Override
	public void reset() {
		if (running) {
			stop();
		}
		listeners.set(null);
	}

	@Override
	public String getName() {
		return NAME;
	}

	@Override
	public String getUserString() {
		return "RemoteIFD interface";
	}
}
