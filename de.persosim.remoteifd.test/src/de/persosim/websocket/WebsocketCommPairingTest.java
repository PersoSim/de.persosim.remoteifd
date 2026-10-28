package de.persosim.websocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.globaltester.cryptoprovider.Crypto;
import org.globaltester.cryptoprovider.bc.ProviderBc;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Pairing a device with the remote IFD, deleting the pairing, and the sessions before and after it, over real TLS
 * with {@link RemoteIfdPhone}. Besides the outcome of each step every test checks what is left behind: no thread of
 * the comm, no listening port, and a pairing store holding only what was paired.
 * <p>
 * The comm is a singleton. A pairing replaces it, and a later session request must not get the pairing comm back:
 * it would announce itself as a pairing server, pair with the old PIN, and, after a successful pairing, not start
 * at all.
 */
public class WebsocketCommPairingTest {

	private static final int CYCLES = 5;

	/** What the comm's threads threw without catching it. A comm must catch everything a peer can cause. */
	private static final List<String> UNCAUGHT = Collections.synchronizedList(new ArrayList<>());
	private static Thread.UncaughtExceptionHandler previousHandler;

	private InMemoryRemoteIfdConfig config;
	private final List<Boolean> handshakes = Collections.synchronizedList(new ArrayList<>());
	private final List<WebsocketComm> started = new ArrayList<>();

	@BeforeClass
	public static void setUpClass() {
		Crypto.setCryptoProvider(ProviderBc.getInstance().getCryptoProviderObject());
		previousHandler = Thread.getDefaultUncaughtExceptionHandler();
		Thread.setDefaultUncaughtExceptionHandler((thread, e) -> UNCAUGHT.add(thread.getName() + ": " + e));
	}

	@AfterClass
	public static void tearDownClass() {
		Thread.setDefaultUncaughtExceptionHandler(previousHandler);
	}

	@Before
	public void setUp() throws Exception {
		config = new InMemoryRemoteIfdConfig();
		UNCAUGHT.clear();
	}

	@After
	public void tearDown() throws Exception {
		for (WebsocketComm comm : started) {
			comm.stop();
		}
		assertTrue("a comm thread outlived the test: " + RemoteIfdLeftovers.commThreads(),
				started.isEmpty() || RemoteIfdLeftovers.awaitEnded(started.get(started.size() - 1)));
		assertEquals("a comm thread died of an exception", List.of(), UNCAUGHT);
	}

	/** What "Start pairing" does: a new comm with the PIN, replacing the current one. */
	private WebsocketComm startPairing(String pin) throws InterruptedException {
		WebsocketComm.setHaveToCreateNewInstance(true);
		WebsocketComm comm = WebsocketComm.getInstance(pin, config, new HandshakeResultListener() {
			@Override
			public void onHandshakeFinished(boolean success) {
				handshakes.add(success);
			}

			@Override
			public void onConnectionClosed() {
				// not of interest here
			}
		});
		return start(comm);
	}

	/** What the Remote IFD comm provider hands out for a session. */
	private WebsocketComm sessionComm() {
		return WebsocketComm.getInstance(null, config, null);
	}

	private WebsocketComm start(WebsocketComm comm) throws InterruptedException {
		comm.setListeners(new ArrayList<>());
		comm.start();
		started.add(comm);
		assertTrue("the comm does not listen", RemoteIfdLeftovers.awaitPort(comm) > 0);
		return comm;
	}

	private void assertNothingLeftBehind(WebsocketComm comm, int port) throws InterruptedException {
		assertTrue("the comm did not end: running=" + comm.isRunning() + ", threads "
				+ RemoteIfdLeftovers.commThreads(), RemoteIfdLeftovers.awaitEnded(comm));
		assertEquals("the comm still reports a port", -1, comm.getLocalPort());
		assertFalse("port " + port + " still accepts connections", RemoteIfdLeftovers.listens(port));
	}

	private boolean isPaired(RemoteIfdPhone phone) {
		return config.getPairedCertificates().containsKey(phone.getCertificate());
	}

	/** Pair, delete, and again, each time with a new PIN and a new phone. Nothing may pile up. */
	@Test
	public void testPairingAndDeletingRepeatedlyLeavesNothingBehind() throws Exception {
		for (int cycle = 1; cycle <= CYCLES; cycle++) {
			String pin = String.format("%04d", 1000 + cycle);
			RemoteIfdPhone phone = new RemoteIfdPhone();
			handshakes.clear();

			WebsocketComm pairing = startPairing(pin);
			int port = pairing.getLocalPort();
			assertTrue("cycle " + cycle + ": the phone could not pair", phone.pair(port, pin));

			assertNothingLeftBehind(pairing, port);
			assertEquals("cycle " + cycle + ": the pairing result", List.of(true), handshakes);
			assertTrue("cycle " + cycle + ": the phone is not stored", isPaired(phone));
			assertEquals("cycle " + cycle + ": what the store holds", 1, config.getPairedCertificates().size());

			config.deletePairedCertificate(phone.getCertificate());
			assertTrue("cycle " + cycle + ": the deleted pairing is still stored",
					config.getPairedCertificates().isEmpty());
		}
	}

	/** A wrong PIN is reported as a failed pairing, stores nothing and ends the pairing server as well. */
	@Test
	public void testAWrongPinIsReportedAndLeavesNothingBehind() throws Exception {
		RemoteIfdPhone phone = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("4711");
		int port = pairing.getLocalPort();

		assertFalse("the phone paired with a wrong PIN", phone.pair(port, "0815"));

		assertNothingLeftBehind(pairing, port);
		assertEquals("the pairing result", List.of(false), handshakes);
		assertTrue("a failed pairing stored something", config.getPairedCertificates().isEmpty());
	}

	/** "Stop pairing" before any phone came: the server and its announcement end. */
	@Test
	public void testStoppingAPairingWithoutAPhoneLeavesNothingBehind() throws Exception {
		WebsocketComm pairing = startPairing("1234");
		int port = pairing.getLocalPort();

		pairing.stop();

		assertNothingLeftBehind(pairing, port);
		assertTrue("nothing was paired", config.getPairedCertificates().isEmpty());
	}

	/**
	 * The defect: after a successful pairing the session comm was the finished pairing comm, whose start died
	 * in its server thread because its server socket was never cleared.
	 */
	@Test
	public void testTheSessionCommAfterASuccessfulPairingServesSessions() throws Exception {
		RemoteIfdPhone phone = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("2222");
		assertTrue("the phone could not pair", phone.pair(pairing.getLocalPort(), "2222"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));

		WebsocketComm session = sessionComm();

		assertNotSame("the session got the pairing comm", pairing, session);
		assertFalse("the session comm pairs", session.isPairing());
		start(session);
		assertTrue("the paired phone could not open a session", phone.canOpenSession(session.getLocalPort()));
		assertTrue("the session comm stopped after one connection", session.isRunning());
	}

	/** After "Stop pairing" a session request must not start the comm as a pairing server with the old PIN. */
	@Test
	public void testTheSessionCommAfterAStoppedPairingServesSessions() throws Exception {
		RemoteIfdPhone phone = new RemoteIfdPhone();
		WebsocketComm first = startPairing("3333");
		assertTrue(phone.pair(first.getLocalPort(), "3333"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(first));
		WebsocketComm stopped = startPairing("4444");
		stopped.stop();
		assertTrue(RemoteIfdLeftovers.awaitEnded(stopped));

		WebsocketComm session = sessionComm();

		assertFalse("the session comm pairs", session.isPairing());
		start(session);
		RemoteIfdPhone stranger = new RemoteIfdPhone();
		assertFalse("the session comm paired with the old PIN", stranger.pair(session.getLocalPort(), "4444"));
		assertTrue("a session comm ended after one connection", session.isRunning());
		assertTrue("the paired phone could not open a session", phone.canOpenSession(session.getLocalPort()));
	}

	/**
	 * A session request while a pairing runs (a click on a reader type during the pairing) gets a session comm and
	 * leaves the running pairing alone: whoever started the pairing stops it.
	 */
	@Test
	public void testASessionRequestDuringAPairingLeavesThePairingRunning() throws Exception {
		RemoteIfdPhone phone = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("5555");

		WebsocketComm session = sessionComm();

		assertNotSame(pairing, session);
		assertFalse(session.isPairing());
		assertTrue("the request stopped the running pairing", pairing.isRunning());
		assertTrue("the pairing failed afterwards", phone.pair(pairing.getLocalPort(), "5555"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));
		assertTrue(isPaired(phone));
		assertTrue("the session comm was asked for again and changed", session == sessionComm());
	}

	/** The same session comm, started and stopped repeatedly, as Start/Stop Simulation do. */
	@Test
	public void testASessionCommCanBeStartedRepeatedly() throws Exception {
		RemoteIfdPhone phone = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("6666");
		assertTrue(phone.pair(pairing.getLocalPort(), "6666"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));
		WebsocketComm session = sessionComm();

		for (int round = 1; round <= CYCLES; round++) {
			start(session);
			int port = session.getLocalPort();
			Socket open = phone.openSession(port);
			assertTrue("round " + round + ": the paired phone could not open a session", open != null);
			session.stop();
			open.close();
			assertNothingLeftBehind(session, port);
		}
		assertEquals("the pairing store changed", 1, config.getPairedCertificates().size());
	}

	/**
	 * A phone that ends its connection after the TLS handshake but before the WebSocket upgrade (a dropped network)
	 * ends that connection only: the reader keeps serving sessions.
	 */
	@Test
	public void testAConnectionEndedBeforeTheUpgradeKeepsTheServerRunning() throws Exception {
		RemoteIfdPhone phone = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("1357");
		assertTrue(phone.pair(pairing.getLocalPort(), "1357"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));
		WebsocketComm session = start(sessionComm());
		int port = session.getLocalPort();

		for (int connection = 1; connection <= 3; connection++) {
			assertTrue("connection " + connection + " was refused", phone.canOpenSession(port));
			Thread.sleep(500);
			assertTrue("connection " + connection + " ended the server", session.isRunning());
			assertTrue("connection " + connection + " closed the port", RemoteIfdLeftovers.listens(port));
		}
	}

	/** A comm whose pairing is over can be started again. Its server socket is cleared when it ends. */
	@Test
	public void testAFinishedPairingCommCanBeStartedAgain() throws Exception {
		RemoteIfdPhone first = new RemoteIfdPhone();
		RemoteIfdPhone second = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("7777");
		assertTrue(first.pair(pairing.getLocalPort(), "7777"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));

		start(pairing);

		assertTrue("the restarted comm cannot pair", second.pair(pairing.getLocalPort(), "7777"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));
		assertTrue(isPaired(first) && isPaired(second));
	}

	/** A deleted pairing is refused at the next session, while a phone still paired is served. */
	@Test
	public void testADeletedPairingIsRefusedAtTheNextSession() throws Exception {
		RemoteIfdPhone kept = new RemoteIfdPhone();
		RemoteIfdPhone deleted = new RemoteIfdPhone();
		WebsocketComm pairing = startPairing("8888");
		assertTrue(kept.pair(pairing.getLocalPort(), "8888"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));
		pairing = startPairing("9999");
		assertTrue(deleted.pair(pairing.getLocalPort(), "9999"));
		assertTrue(RemoteIfdLeftovers.awaitEnded(pairing));

		config.deletePairedCertificate(deleted.getCertificate());
		WebsocketComm session = start(sessionComm());

		assertFalse("the deleted phone opened a session", deleted.canOpenSession(session.getLocalPort()));
		assertTrue("the refusal ended the server", session.isRunning());
		assertTrue("the phone still paired was refused", kept.canOpenSession(session.getLocalPort()));
	}
}
