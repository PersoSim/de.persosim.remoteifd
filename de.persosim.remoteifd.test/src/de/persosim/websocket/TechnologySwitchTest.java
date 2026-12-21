package de.persosim.websocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.globaltester.cryptoprovider.Crypto;
import org.globaltester.cryptoprovider.bc.ProviderBc;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import de.persosim.driver.connector.Activator;
import de.persosim.driver.connector.CommManager;
import de.persosim.driver.connector.CommProvider;
import de.persosim.driver.connector.DriverConnectorFactoryImpl;
import de.persosim.driver.connector.IfdComm;
import de.persosim.driver.connector.VirtualDriverComm;
import de.persosim.driver.connector.exceptions.IfdCreationException;
import de.persosim.driver.connector.ui.parts.ReaderPart;
import de.persosim.simulator.preferences.PreferenceConstants;
import de.persosim.simulator.preferences.PreferenceConstants.ReaderType;

/**
 * Switching technologies and reader types the way the Technology Selection page does, with the real
 * {@link ReaderPart}, and starting and stopping the simulation in between (the reader's part of "Start Simulation"
 * and "Stop Simulation"). Remote IFD runs for real (a paired {@link RemoteIfdPhone} has to be able to open a
 * session), the Virtual PCSC Driver against a {@link FakeVirtualDriver}. VSmartcard and CL Verify A are
 * {@link StubComm}s, since they need a peer of their own.
 * <p>
 * Every Remote IFD scenario pairs a phone first: after a pairing, the session comm handed out for a technology or
 * reader type click must not be the finished pairing comm, which does not start.
 * <p>
 * Needs a display (the reader builds its widgets). Without one the class skips itself.
 */
public class TechnologySwitchTest {

	private static final String REMOTE_IFD = PreferenceConstants.PREF_COMM_TYPE_WEBSOCKET;
	private static final String VIRTUAL_PCSC = PreferenceConstants.PREF_COMM_TYPE_VIRTUAL;
	private static final String VSMARTCARD = PreferenceConstants.PREF_COMM_TYPE_VSMARTCARD;
	private static final String CL_VERIFY = PreferenceConstants.PREF_COMM_TYPE_CLVERIFYA;
	private static final long WAIT_MS = 5000;
	private static final int ROUNDS = 3;

	private static final List<String> UNCAUGHT = Collections.synchronizedList(new ArrayList<>());
	private static Thread.UncaughtExceptionHandler previousHandler;
	private static Display display;

	private final List<String> dialogs = new ArrayList<>();
	private final StubComm vsmartcard = new StubComm(VSMARTCARD);
	private final StubComm clVerify = new StubComm(CL_VERIFY);

	private InMemoryRemoteIfdConfig config;
	private RemoteIfdPhone phone;
	private FakeVirtualDriver driver;
	private CommProvider virtualDriverProvider;
	private CommProvider remoteIfdProvider;
	private CommProvider externalProvider;
	private Shell shell;
	private ReaderPart reader;
	private Listener dialogGuard;
	private int pairings;

	@BeforeClass
	public static void setUpClass() {
		try {
			display = new Display();
		} catch (SWTError | UnsatisfiedLinkError e) {
			Assume.assumeNoException("the reader needs a display, skipping", e);
		}
		Crypto.setCryptoProvider(ProviderBc.getInstance().getCryptoProviderObject());
		// No OSGi here, so no service registry to hand the reader its connector factory.
		Activator.setFactoryOutsideOsgi(new DriverConnectorFactoryImpl());
		previousHandler = Thread.getDefaultUncaughtExceptionHandler();
		Thread.setDefaultUncaughtExceptionHandler((thread, e) -> UNCAUGHT.add(thread.getName() + ": " + e));
	}

	@AfterClass
	public static void tearDownClass() {
		Activator.setFactoryOutsideOsgi(null);
		Thread.setDefaultUncaughtExceptionHandler(previousHandler);
		if (display != null && !display.isDisposed()) {
			display.dispose();
		}
	}

	@Before
	public void setUp() throws Exception {
		driver = new FakeVirtualDriver();
		UNCAUGHT.clear();
		config = new InMemoryRemoteIfdConfig();
		phone = new RemoteIfdPhone();

		// What the bundle activators register: the Remote IFD session comm, and the two external readers.
		remoteIfdProvider = type -> REMOTE_IFD.equals(type) || type == null
				? WebsocketComm.getInstance(null, config, null)
				: null;
		externalProvider = type -> {
			if (VSMARTCARD.equals(type)) {
				return vsmartcard;
			}
			return CL_VERIFY.equals(type) ? clVerify : null;
		};
		CommManager.addCommProvider(remoteIfdProvider);
		CommManager.addCommProvider(externalProvider);
		// The application reaches the native driver on VirtualDriverComm.DEFAULT_PORT (5678), the correct port outside
		// tests. The test does not use it: an installed Virtual PCSC Driver (on Windows) or the tests of
		// de.persosim.driver.connector.test running in a parallel build may hold it. The fake driver listens on a free
		// port instead, and this provider hands out the comm for that port. It has to come before the provider of
		// CommManager itself, which always uses 5678.
		virtualDriverProvider = type -> VIRTUAL_PCSC.equals(type) || type == null ? virtualDriverComm() : null;
		addCommProviderFirst(virtualDriverProvider);
		// A fresh session comm, as after an application start.
		WebsocketComm.setHaveToCreateNewInstance(true);
		WebsocketComm.getInstance(null, config, null);

		// A dialog would wait for a click nobody makes: close it, and fail the test for it.
		dialogGuard = event -> {
			if (event.widget instanceof Shell dialog && dialog != shell) {
				dialogs.add(dialog.getText());
				display.asyncExec(() -> {
					if (!dialog.isDisposed()) {
						dialog.close();
					}
				});
			}
		};
		display.addFilter(SWT.Show, dialogGuard);

		shell = new Shell(display);
		shell.setSize(600, 700);
		reader = new ReaderPart();
		reader.createComposite(shell);
		pump();
	}

	@After
	public void tearDown() throws Exception {
		if (reader != null) {
			reader.stopActiveComm();
		}
		if (shell != null && !shell.isDisposed()) {
			shell.dispose();
		}
		if (dialogGuard != null) {
			display.removeFilter(SWT.Show, dialogGuard);
		}
		CommManager.removeCommProvider(virtualDriverProvider);
		CommManager.removeCommProvider(remoteIfdProvider);
		CommManager.removeCommProvider(externalProvider);
		WebsocketComm current = WebsocketComm.getInstance(null, config, null);
		current.stop();
		if (driver != null) {
			driver.close();
		}
		assertTrue("a remote IFD thread outlived the test: " + RemoteIfdLeftovers.commThreads(),
				RemoteIfdLeftovers.awaitEnded(current));
		assertEquals("a thread died of an exception", UNCAUGHT, List.of());
		assertEquals("a dialog appeared", List.of(), dialogs);
	}

	private IfdComm virtualDriverComm() {
		try {
			return new VirtualDriverComm(VirtualDriverComm.DEFAULT_HOST, driver.port());
		} catch (IfdCreationException e) {
			throw new IllegalStateException("no Virtual PCSC Driver comm for the fake driver", e);
		}
	}

	/** CommManager asks its providers in order and offers no way to add one in front. */
	@SuppressWarnings("unchecked")
	private static void addCommProviderFirst(CommProvider provider) throws ReflectiveOperationException {
		Field field = CommManager.class.getDeclaredField("providers");
		field.setAccessible(true);
		((List<CommProvider>) field.get(null)).add(0, provider);
	}

	// --- what the application does ---------------------------------------------------------------------------

	/** A click on a technology or reader type: TechnologySelection's selection listener. */
	private void select(String commType, ReaderType readerType) {
		reader.switchReaderType(ReaderType.NONE, null, false);
		IfdComm comm = CommManager.getCommForType(commType);
		if (comm == null) {
			comm = CommManager.getDefaultComm();
		}
		reader.switchReaderType(readerType, comm, true);
		pump();
	}

	/** The reader's part of "Start Simulation". */
	private void startSimulation() {
		reader.restartReader();
		pump();
	}

	/** The reader's part of "Stop Simulation". */
	private void stopSimulation() {
		reader.switchReaderType(ReaderType.NONE, null, false);
		pump();
	}

	/** "Start pairing" on the Remote IFD panel, a phone pairing, and the pairing ending by itself. */
	private void pair() throws Exception {
		String pin = String.format("%04d", 4000 + ++pairings);
		WebsocketComm.setHaveToCreateNewInstance(true);
		WebsocketComm pairing = WebsocketComm.getInstance(pin, config, null);
		reader.attachPcscListeners(pairing);
		pairing.start();
		int port = RemoteIfdLeftovers.awaitPort(pairing);
		assertTrue("pairing " + pairings + ": the phone could not pair", phone.pair(port, pin));
		assertTrue("pairing " + pairings + ": the pairing server did not end", RemoteIfdLeftovers.awaitEnded(pairing));
		assertTrue(config.getPairedCertificates().containsKey(phone.getCertificate()));
	}

	// --- what is checked -------------------------------------------------------------------------------------

	private IfdComm currentComm() throws ReflectiveOperationException {
		Field field = ReaderPart.class.getDeclaredField("currentComm");
		field.setAccessible(true);
		return (IfdComm) field.get(reader);
	}

	private ReaderType readerType() throws ReflectiveOperationException {
		Field field = ReaderPart.class.getDeclaredField("type");
		field.setAccessible(true);
		return (ReaderType) field.get(reader);
	}

	/** Started with the given technology and reader type, and really serving it. */
	private void assertServes(String commType, ReaderType readerType, String step) throws Exception {
		IfdComm comm = currentComm();
		assertEquals(step + ": the technology", commType, comm.getName());
		assertEquals(step + ": the reader type", readerType, readerType());
		assertTrue(step + ": the simulation did not start", reader.isCommRunning());
		if (comm instanceof WebsocketComm remoteIfd) {
			assertFalse(step + ": Remote IFD runs as a pairing server", remoteIfd.isPairing());
			int port = RemoteIfdLeftovers.awaitPort(remoteIfd);
			assertTrue(step + ": Remote IFD does not listen", port > 0);
			assertTrue(step + ": the paired phone could not open a session", phone.canOpenSession(port));
			Thread.sleep(200);
			assertTrue(step + ": a session ended the server", remoteIfd.isRunning());
		} else if (comm instanceof VirtualDriverComm) {
			assertTrue(step + ": no connection to the driver", awaitDriverSessions(1));
		}
	}

	/** Stopped: no part of the technology runs. */
	private void assertStopped(String step) throws Exception {
		assertFalse(step + ": the simulation did not stop", reader.isCommRunning());
		assertTrue(step + ": a Remote IFD thread is left: " + RemoteIfdLeftovers.commThreads(),
				RemoteIfdLeftovers.commThreads().isEmpty() || awaitNoCommThreads());
		assertTrue(step + ": the connection to the driver is still open", awaitDriverSessions(0));
	}

	private boolean awaitDriverSessions(int expected) throws InterruptedException {
		long deadline = System.currentTimeMillis() + WAIT_MS;
		while (driver.openSessions() != expected && System.currentTimeMillis() < deadline) {
			Thread.sleep(50);
		}
		return driver.openSessions() == expected;
	}

	private static boolean awaitNoCommThreads() throws InterruptedException {
		long deadline = System.currentTimeMillis() + WAIT_MS;
		while (!RemoteIfdLeftovers.commThreads().isEmpty() && System.currentTimeMillis() < deadline) {
			Thread.sleep(50);
		}
		return RemoteIfdLeftovers.commThreads().isEmpty();
	}

	/** Selects, starts, checks, stops, checks. */
	private void run(String commType, ReaderType readerType, String step) throws Exception {
		select(commType, readerType);
		startSimulation();
		assertServes(commType, readerType, step);
		stopSimulation();
		assertStopped(step);
	}

	private static void pump() {
		while (display.readAndDispatch()) {
			// process what the switch queued
		}
	}

	// --- Basic and Standard Reader ---------------------------------------------------------------------------

	/** Basic and Standard in turn on Remote IFD, with a pairing before the first switch and in the middle. */
	@Test
	public void testBasicAndStandardInTurnOnRemoteIfd() throws Exception {
		select(REMOTE_IFD, ReaderType.BASIC);
		pair();
		for (int round = 1; round <= ROUNDS; round++) {
			if (round == 2) {
				pair();
			}
			run(REMOTE_IFD, ReaderType.STANDARD, "round " + round + ", Standard");
			run(REMOTE_IFD, ReaderType.BASIC, "round " + round + ", Basic");
		}
	}

	/** Basic and Standard in turn on the Virtual PCSC Driver. */
	@Test
	public void testBasicAndStandardInTurnOnVirtualPcsc() throws Exception {
		for (int round = 1; round <= ROUNDS; round++) {
			run(VIRTUAL_PCSC, ReaderType.STANDARD, "round " + round + ", Standard");
			run(VIRTUAL_PCSC, ReaderType.BASIC, "round " + round + ", Basic");
		}
	}

	/** A reader type switch without stopping in between: clicks while the page is shown, then one start. */
	@Test
	public void testSeveralReaderTypeClicksBeforeTheStart() throws Exception {
		select(REMOTE_IFD, ReaderType.STANDARD);
		pair();
		for (int click = 1; click <= ROUNDS; click++) {
			select(REMOTE_IFD, ReaderType.BASIC);
			select(REMOTE_IFD, ReaderType.STANDARD);
		}
		startSimulation();
		assertServes(REMOTE_IFD, ReaderType.STANDARD, "after the clicks");
		stopSimulation();
		assertStopped("after the clicks");
	}

	// --- Remote IFD and Virtual PCSC Driver in turn ----------------------------------------------------------

	/** One technology, then the other (or the same again), and back, twice, with the reader type alternating. */
	private void inTurn(String first, String second) throws Exception {
		select(REMOTE_IFD, ReaderType.BASIC);
		pair();
		for (int round = 1; round <= 2; round++) {
			run(first, ReaderType.BASIC, "round " + round + ", " + first);
			run(second, ReaderType.STANDARD, "round " + round + ", " + second);
		}
	}

	@Test
	public void testRemoteIfdThenRemoteIfd() throws Exception {
		inTurn(REMOTE_IFD, REMOTE_IFD);
	}

	@Test
	public void testRemoteIfdThenVirtualPcsc() throws Exception {
		inTurn(REMOTE_IFD, VIRTUAL_PCSC);
	}

	@Test
	public void testVirtualPcscThenRemoteIfd() throws Exception {
		inTurn(VIRTUAL_PCSC, REMOTE_IFD);
	}

	@Test
	public void testVirtualPcscThenVirtualPcsc() throws Exception {
		inTurn(VIRTUAL_PCSC, VIRTUAL_PCSC);
	}

	// --- via VSmartcard or CL Verify A, back to Remote IFD or the Virtual PCSC Driver ------------------------

	/**
	 * From Remote IFD or the Virtual PCSC Driver to the external reader (selected, started and stopped) and then
	 * back to the given technology, for both starting technologies.
	 */
	private void via(String external, String back) throws Exception {
		StubComm stub = VSMARTCARD.equals(external) ? vsmartcard : clVerify;
		select(REMOTE_IFD, ReaderType.BASIC);
		pair();
		for (String from : List.of(REMOTE_IFD, VIRTUAL_PCSC)) {
			String path = from + " -> " + external + " -> " + back;
			run(from, ReaderType.STANDARD, path + ", first");

			select(external, ReaderType.EXTERNAL);
			assertEquals(path + ": the external reader", external, currentComm().getName());
			assertFalse(path + ": selecting the external reader started it", stub.isRunning());
			startSimulation();
			assertTrue(path + ": the external reader did not start", stub.isRunning());
			stopSimulation();
			assertFalse(path + ": the external reader did not stop", stub.isRunning());
			assertStopped(path + ", external");

			run(back, ReaderType.BASIC, path + ", back");
		}
	}

	@Test
	public void testViaVSmartcardBackToRemoteIfd() throws Exception {
		via(VSMARTCARD, REMOTE_IFD);
	}

	@Test
	public void testViaVSmartcardBackToVirtualPcsc() throws Exception {
		via(VSMARTCARD, VIRTUAL_PCSC);
	}

	@Test
	public void testViaClVerifyBackToRemoteIfd() throws Exception {
		via(CL_VERIFY, REMOTE_IFD);
	}

	@Test
	public void testViaClVerifyBackToVirtualPcsc() throws Exception {
		via(CL_VERIFY, VIRTUAL_PCSC);
	}
}
