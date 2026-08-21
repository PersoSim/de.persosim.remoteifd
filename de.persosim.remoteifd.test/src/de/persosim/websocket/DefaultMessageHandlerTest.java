package de.persosim.websocket;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import de.persosim.driver.connector.IfdInterface;
import de.persosim.driver.connector.pcsc.PcscCallResult;
import de.persosim.driver.connector.pcsc.PcscConstants;
import de.persosim.driver.connector.pcsc.PcscListener;
import de.persosim.driver.connector.pcsc.SimplePcscCallResult;

/**
 * How the handler treats the listener list it was given: it belongs to the caller, so it stays a live view,
 * and it is walked as a snapshot, so a registration during the walk cannot break it.
 */
public class DefaultMessageHandlerTest {

	private static DefaultMessageHandler handlerFor(List<PcscListener> listeners) {
		return new DefaultMessageHandler(listeners, null, null);
	}

	private static String call(DefaultMessageHandler handler) {
		PcscCallResult result = handler.doPcsc(IfdInterface.PCSC_FUNCTION_IS_ICC_PRESENT,
				Collections.emptyList());
		return result.getEncoded();
	}

	/**
	 * The list is not copied at construction: a listener registered afterwards (as
	 * {@code IfdConnectorImpl.addListener} does) has to answer the call.
	 */
	@Test
	public void testAListenerRegisteredAfterwardsIsSeen() {
		List<PcscListener> listeners = new ArrayList<>();
		DefaultMessageHandler handler = handlerFor(listeners);

		listeners.add(data -> new SimplePcscCallResult(PcscConstants.IFD_SUCCESS));

		assertEquals(new SimplePcscCallResult(PcscConstants.IFD_SUCCESS).getEncoded(), call(handler));
	}

	/** Without a listener there is nobody to answer, and that is reported as IFD_NOT_SUPPORTED. */
	@Test
	public void testAnEmptyListIsAnsweredWithNotSupported() {
		assertEquals(new SimplePcscCallResult(PcscConstants.IFD_NOT_SUPPORTED).getEncoded(),
				call(handlerFor(new ArrayList<>())));
		assertEquals(new SimplePcscCallResult(PcscConstants.IFD_NOT_SUPPORTED).getEncoded(),
				call(handlerFor(null)));
	}

	/**
	 * A registration while the handler walks the list must not break the walk. The caller's list is shared, so
	 * this happens whenever a listener is added during a PCSC call. Iterating the list itself would end in a
	 * ConcurrentModificationException.
	 */
	@Test
	public void testARegistrationDuringTheWalkDoesNotBreakIt() {
		List<PcscListener> listeners = new ArrayList<>();
		listeners.add(data -> {
			listeners.add(other -> new SimplePcscCallResult(PcscConstants.IFD_SUCCESS));
			return null;
		});

		// The listener added during the walk answers the *next* call, not this one.
		assertEquals(new SimplePcscCallResult(PcscConstants.IFD_NOT_SUPPORTED).getEncoded(),
				call(handlerFor(listeners)));
		assertEquals(new SimplePcscCallResult(PcscConstants.IFD_SUCCESS).getEncoded(),
				call(handlerFor(listeners)));
	}
}
