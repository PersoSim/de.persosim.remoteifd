package de.persosim.websocket;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import java.io.IOException;
import org.junit.Test;

import de.persosim.simulator.utils.Utils;
import de.persosim.websocket.Frame.Opcode;

public class WebsocketProtocolTest {

	HandshakeHandler handshakeNullHandler = new HandshakeHandler(null, null) {
		
		@Override
		public boolean handle() {
			return true;
		}
	};
	
	private static String getStringOfLength(int length) {
		char[] value = new char[length];
		Arrays.fill(value, ' ');
		return new String(value);
	}
	
	/**
	 * A handler with a status message: the polling thread sends exactly its UTF-8 bytes.
	 */
	@Test
	public void testStatusMessageOfHandlerIsSent() {
		byte[] bytes = WebSocketProtocol.statusMessageBytes(new StatusMessageHandler("{\"msg\":\"IFDStatus\"}"));
		assertArrayEquals("{\"msg\":\"IFDStatus\"}".getBytes(StandardCharsets.UTF_8), bytes);
	}

	/**
	 * While no IFD protocol is negotiated, the handler has no status message: nothing is sent, and the polling
	 * thread must not die with a NullPointerException.
	 */
	@Test
	public void testNoStatusMessageIsNotSent() {
		assertNull(WebSocketProtocol.statusMessageBytes(new StatusMessageHandler(null)));
		assertNull(WebSocketProtocol.statusMessageBytes(null));
	}

	/**
	 * A connection that was shut down writes nothing. This is the ordinary end of a session (a
	 * pairing closes right after it succeeded). Otherwise the card-status polling thread writes into the dead
	 * channel and reports an error once per successful pairing.
	 */
	@Test
	public void testAShutDownConnectionWritesNothing() throws IOException {
		ByteArrayOutputStream written = new ByteArrayOutputStream();
		WebSocketProtocol protocol = new WebSocketProtocol(new ByteArrayInputStream(new byte[0]), written,
				new StatusMessageHandler("{\"msg\":\"IFDStatus\"}"), handshakeNullHandler);

		protocol.shutdown();
		// The connection ran its course, so handleConnection returns without writing into the closed channel.
		protocol.handleConnection();

		assertEquals("nothing may be written into a closed connection", 0, written.size());
	}

	/** Shutting down twice, or without a connection ever running, is harmless. */
	@Test
	public void testShutdownIsIdempotent() throws IOException {
		ByteArrayOutputStream written = new ByteArrayOutputStream();
		WebSocketProtocol protocol = new WebSocketProtocol(new ByteArrayInputStream(new byte[0]),
				written, new StatusMessageHandler(null), handshakeNullHandler);

		protocol.shutdown();
		protocol.shutdown();
		protocol.handleConnection();

		assertEquals(0, written.size());
	}

	/** A handler that answers with the given status message (or none at all). */
	private static class StatusMessageHandler implements MessageHandler {

		private final String statusMessage;

		StatusMessageHandler(String statusMessage) {
			this.statusMessage = statusMessage;
		}

		@Override
		public String message(String incomingMessage) {
			return null;
		}

		@Override
		public boolean isIccAvailable() {
			return true;
		}

		@Override
		public String getStatusMessage() {
			return statusMessage;
		}
	}

	@Test
	public void testMaxShort() {
		testMessage(getStringOfLength(Short.MAX_VALUE));
	}
	
	@Test
	public void testLongerThanShort() {
		testMessage(getStringOfLength(Short.MAX_VALUE+1));
	}
	
	@Test
	public void testDoubleShort() {
		testMessage(getStringOfLength(Short.MAX_VALUE*2));
	}
	
	@Test
	public void testBiggerThanDoubleShort() {
		testMessage(getStringOfLength(Short.MAX_VALUE*2+1));
	}
	
	@Test
	public void testMaxUnsignedShort() {
		testMessage(getStringOfLength(65535));
	}
	
	@Test
	public void testBiggerThanUnsignedShort() {
		testMessage(getStringOfLength(65535+1));
	}
	
	@Test
	public void testSmall() {
		testMessage(getStringOfLength(32));
	}
	
	public void testMessage(String message) {
		Frame frame = new Frame();
		frame.setFin(true);
		frame.setOpcode(Opcode.TEXT);
		frame.setPayload(message.getBytes(StandardCharsets.UTF_8));
		
		byte [] inputMessage = Utils.concatByteArrays(frame.getHeaderBytes(), frame.getPayload());		
		
		InputStream inputStream = new ByteArrayInputStream(inputMessage);
		OutputStream outputStream = new ByteArrayOutputStream();
		MessageHandler messageHandler = new MessageHandler() {
			int counter = 0;
			@Override
			public String message(String incomingMessage) {
				counter ++;
				assertEquals(message, incomingMessage);
				assertEquals("Expecting only one message", 1, counter);
				return "";
			}
			
			@Override
			public boolean isIccAvailable() {
				return true;
			}
			
			@Override
			public String getStatusMessage() {
				return "";
			}
		};
		WebSocketProtocol protocol = new WebSocketProtocol(inputStream, outputStream, messageHandler, handshakeNullHandler);
		protocol.handleConnection();
	}
}
