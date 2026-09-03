package de.persosim.websocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONObject;
import org.junit.Test;

import de.persosim.driver.connector.IfdInterface;
import de.persosim.driver.connector.UnsignedInteger;
import de.persosim.driver.connector.features.PersoSimPcscProcessor;
import de.persosim.driver.connector.pcsc.PcscCallData;
import de.persosim.driver.connector.pcsc.PcscCallResult;
import de.persosim.driver.connector.pcsc.PcscConstants;
import de.persosim.driver.connector.pcsc.PcscListener;
import de.persosim.driver.connector.pcsc.SimplePcscCallResult;
import de.persosim.simulator.utils.Utils;
import de.persosim.websocket.IfdProtocolWebSocket.ContextProvider;

/**
 * Tests for the two messages a client sends around PACE, {@code IFDDestroyPACEChannel} and
 * {@code IFDError}, and for the format of an error message.
 * <p>
 * The AusweisApp 2.5.4 (session of 2026-09-02) sends {@code IFDDestroyPACEChannel} after every PACE, a failed one
 * included, and waits 5 s for the response. An error sent in reply must carry the message type {@code "IFDError"}
 * and a {@code ContextHandle}, or the app rejects it. An {@code IFDError} from the client must not be answered with
 * another error. Otherwise both sides keep answering each other (280219 messages in one session) until the app
 * gives up the workflow ({@code Maintain_Card_Connection_Pace_Unrecoverable}).
 */
public class IfdErrorAndDestroyTest {

	private static final String CONTEXT_HANDLE_VALUE = "PersoSimContextHandle";
	/** Any type this side does not know. The client's own error is a case of its own. */
	private static final String UNKNOWN_TYPE = "IFDSomethingElse";
	/** The PACE feature's own control code, not the one of the feature request. */
	private static final int PACE_CONTROL_CODE = 0x42000db2;

	/** The type as TR-03112-6 spells it. A client sends and expects this exact string. */
	@Test
	public void testTheErrorMessageTypeIsSpelledAsTheClientSpellsIt() {
		assertEquals("IFDError", IfdProtocolWebSocket.IFD_ERROR);
		assertEquals("IFDDestroyPACEChannel", IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL);
		assertEquals("IFDDestroyPACEChannelResponse", IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL_RESPONSE);
	}

	/** An error from the client is not answered. Answering it would start an endless exchange of errors. */
	@Test
	public void testTheClientsErrorIsNotAnswered() {
		assertNull("an IFDError must not be answered",
				new IfdProtocolWebSocketV0().message(message(IfdProtocolWebSocket.IFD_ERROR), new TestContext()));
		assertNull("nor by the newer protocol",
				new IfdProtocolWebSocketV2().message(message(IfdProtocolWebSocket.IFD_ERROR), new TestContext()));
	}

	/**
	 * Destroying the PACE channel is answered with its response, with the handles the client needs. In the
	 * sequence it really arrives in: a connected slot, then the destroy that follows a PACE.
	 */
	@Test
	public void testDestroyPaceChannelIsAnswered() {
		IfdProtocolWebSocketV0 protocol = new IfdProtocolWebSocketV0();
		TestContext context = new TestContext();
		String slotHandle = protocol.message(message(IfdProtocolWebSocket.IFD_CONNECT), context)
				.getString(IfdProtocolWebSocket.SLOT_HANDLE);

		JSONObject response = protocol.message(message(IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL), context);

		assertNotNull("the message must be answered at all", response);
		assertEquals(IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL_RESPONSE,
				response.getString(IfdProtocolWebSocket.MSG));
		assertEquals(CONTEXT_HANDLE_VALUE, response.getString(IfdProtocolWebSocket.CONTEXT_HANDLE));
		assertEquals("the answer belongs to the connected slot", slotHandle,
				response.getString(IfdProtocolWebSocket.SLOT_HANDLE));
		assertEquals(Tr03112codes.RESULT_MAJOR_OK, response.getString(IfdProtocolWebSocket.RESULT_MAJOR));
	}

	/** The protocol the app negotiates is v2. It hands the message down, so the answer is the same. */
	@Test
	public void testTheNewerProtocolAnswersItToo() {
		JSONObject response = new IfdProtocolWebSocketV2()
				.message(message(IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL), new TestContext());

		assertNotNull("the message must be answered at all", response);
		assertEquals(IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL_RESPONSE,
				response.getString(IfdProtocolWebSocket.MSG));
	}

	/** A destroy that the connector refuses is reported as an error in the response to the request. */
	@Test
	public void testAFailedDestroyIsReportedAsAnError() {
		TestContext context = new TestContext();
		context.destroySucceeds = false;

		JSONObject response = new IfdProtocolWebSocketV0()
				.message(message(IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL), context);

		assertEquals(IfdProtocolWebSocket.IFD_DESTROY_PACE_CHANNEL_RESPONSE,
				response.getString(IfdProtocolWebSocket.MSG));
		assertEquals(Tr03112codes.RESULT_MAJOR_ERROR, response.getString(IfdProtocolWebSocket.RESULT_MAJOR));
		assertEquals(Tr03112codes.TERMINAL_RESULT_TERMINAL_ACCESS_ERROR,
				response.getString(IfdProtocolWebSocket.RESULT_MINOR));
	}

	/**
	 * An unknown message type is still answered with an error, but one the client can read: with the type spelled
	 * correctly and with the ContextHandle, without which the client discards it.
	 */
	@Test
	public void testAnUnknownMessageIsAnsweredWithAReadableError() {
		JSONObject response = new IfdProtocolWebSocketV0().message(message(UNKNOWN_TYPE), new TestContext());

		assertEquals(IfdProtocolWebSocket.IFD_ERROR, response.getString(IfdProtocolWebSocket.MSG));
		assertEquals(CONTEXT_HANDLE_VALUE, response.getString(IfdProtocolWebSocket.CONTEXT_HANDLE));
		assertEquals(Tr03112codes.RESULT_MAJOR_ERROR, response.getString(IfdProtocolWebSocket.RESULT_MAJOR));
		assertEquals(Tr03112codes.TERMINAL_RESULT_TERMINAL_UNKNOWN_ACTION,
				response.getString(IfdProtocolWebSocket.RESULT_MINOR));
	}

	/** The same through the handler: an error of the client leaves the connection silent. */
	@Test
	public void testTheHandlerDoesNotAnswerTheClientsError() {
		DefaultMessageHandler handler = new DefaultMessageHandler(new ArrayList<>(), null, null);

		assertNull("an IFDError must not be answered",
				handler.message(message(IfdProtocolWebSocket.IFD_ERROR).toString()));
	}

	/**
	 * A message arriving before a protocol was negotiated is answered with an error that carries its type and
	 * handle. Without them the client reported "Missing value msg".
	 */
	@Test
	public void testAnErrorWithoutANegotiatedProtocolIsReadable() {
		DefaultMessageHandler handler = new DefaultMessageHandler(new ArrayList<>(), null, null);

		JSONObject response = new JSONObject(handler.message(message(UNKNOWN_TYPE).toString()));

		assertEquals(IfdProtocolWebSocket.IFD_ERROR, response.getString(IfdProtocolWebSocket.MSG));
		assertTrue("the ContextHandle belongs to the answer", response.has(IfdProtocolWebSocket.CONTEXT_HANDLE));
		assertEquals(Tr03112codes.TERMINAL_RESULT_COMMON_UNSUPPORTED_PROTOCOL,
				response.getString(IfdProtocolWebSocket.RESULT_MINOR));
	}

	/**
	 * The destroy reaches the connector as the PACE feature's destroy function on a PC/SC device control, the same
	 * call a reader makes.
	 */
	@Test
	public void testTheDestroyIsHandedToTheConnectorAsAPcscCall() {
		UnsignedInteger paceControlCode = new UnsignedInteger(PACE_CONTROL_CODE);
		List<byte[]> seenFunctions = new ArrayList<>();
		List<PcscListener> listeners = new ArrayList<>();
		listeners.add(data -> {
			if (!IfdInterface.PCSC_FUNCTION_DEVICE_CONTROL.equals(data.getFunction())) {
				return null;
			}
			UnsignedInteger controlCode = new UnsignedInteger(data.getParameters().get(0));
			if (PcscConstants.CONTROL_CODE_GET_FEATURE_REQUEST.equals(controlCode)) {
				// One feature definition: the PACE feature with its control code.
				return new SimplePcscCallResult(PcscConstants.IFD_SUCCESS, Utils.concatByteArrays(
						new byte[] { PersoSimPcscProcessor.FEATURE_CONTROL_CODE, 4 },
						paceControlCode.getAsByteArray()));
			}
			if (paceControlCode.equals(controlCode)) {
				seenFunctions.add(data.getParameters().get(1));
				return new SimplePcscCallResult(PcscConstants.IFD_SUCCESS, new byte[] { 0, 0, 0, 0, 0, 0 });
			}
			return null;
		});

		assertTrue("the destroy was not successful",
				new DefaultMessageHandler(listeners, null, null).pcscPerformDestroyPaceChannel());
		assertEquals("exactly one PACE call was expected", 1, seenFunctions.size());
		assertEquals("the destroy function of the PACE feature was expected",
				PersoSimPcscProcessor.FUNCTION_DESTROY_PACE_CHANNEL, seenFunctions.get(0)[0]);
	}

	/** If nobody answers the PC/SC call, the response reports an error. */
	@Test
	public void testADestroyNobodyAnswersIsReported() {
		List<PcscListener> listeners = new ArrayList<>();
		listeners.add(data -> {
			if (PcscConstants.CONTROL_CODE_GET_FEATURE_REQUEST
					.equals(new UnsignedInteger(data.getParameters().get(0)))) {
				return new SimplePcscCallResult(PcscConstants.IFD_SUCCESS, Utils.concatByteArrays(
						new byte[] { PersoSimPcscProcessor.FEATURE_CONTROL_CODE, 4 },
						new UnsignedInteger(PACE_CONTROL_CODE).getAsByteArray()));
			}
			return null;
		});

		assertFalse("an unanswered call is no success",
				new DefaultMessageHandler(listeners, null, null).pcscPerformDestroyPaceChannel());
	}

	private static JSONObject message(String messageType) {
		JSONObject message = new JSONObject();
		message.put(IfdProtocolWebSocket.MSG, messageType);
		message.put(IfdProtocolWebSocket.CONTEXT_HANDLE, CONTEXT_HANDLE_VALUE);
		return message;
	}

	/** A context that answers what the protocol asks of it, without a connector behind it. */
	private static class TestContext implements ContextProvider {

		private boolean destroySucceeds = true;

		@Override
		public String getContextHandle() {
			return CONTEXT_HANDLE_VALUE;
		}

		@Override
		public String getDeviceName() {
			return "PersoSim";
		}

		@Override
		public boolean isIccAvailable() {
			return true;
		}

		@Override
		public byte[] pcscPerformGetReaderPaceCapabilities() {
			return new byte[] { 1, 0 };
		}

		@Override
		public byte[] pcscTransmit(byte[] inputApdu) {
			return new byte[] { (byte) 0x90, 0 };
		}

		@Override
		public byte[] pcscPerformModifyPin(byte[] byteArray) {
			return null;
		}

		@Override
		public byte[] pcscPerformEstablishPaceChannel(byte[] byteArray) {
			return null;
		}

		@Override
		public boolean pcscPerformDestroyPaceChannel() {
			return destroySucceeds;
		}

		@Override
		public boolean pcscPowerIcc(UnsignedInteger ifdPowerUp) {
			return true;
		}

		@Override
		public PcscCallResult doPcsc(UnsignedInteger function, List<byte[]> parameters) {
			return new SimplePcscCallResult(PcscConstants.IFD_SUCCESS);
		}

		@Override
		public Map<Byte, UnsignedInteger> pcscPerformGetFeatures() {
			Map<Byte, UnsignedInteger> features = new HashMap<>();
			features.put(PersoSimPcscProcessor.FEATURE_CONTROL_CODE, new UnsignedInteger(PACE_CONTROL_CODE));
			return features;
		}
	}
}
