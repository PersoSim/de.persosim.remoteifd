package de.persosim.websocket;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import org.globaltester.logging.BasicLogger;
import org.globaltester.logging.tags.LogLevel;
import org.globaltester.logging.tags.LogTag;

import de.persosim.simulator.log.PersoSimLogTags;
import de.persosim.simulator.utils.HexString;
import de.persosim.simulator.utils.Utils;
import de.persosim.websocket.Frame.Opcode;

public class WebSocketProtocol
{

	private DataInputStream inputStream;
	private DataOutputStream outputStream;
	private MessageHandler messageHandler;
	private HandshakeHandler handshakeHandler;

	private Frame joinedFrame = null;

	/**
	 * {@code true} once this connection is over, either because the peer closed it or because our own side stopped
	 * the comm ({@link #shutdown()}). Read and written by the connection thread and by the card-status polling
	 * thread, hence volatile.
	 */
	private volatile boolean connectionClosed;

	/** The card-status polling thread of this connection, so {@link #shutdown()} can end it. */
	@SuppressWarnings("java:S3077") // only the reference is shared
	private volatile Thread iccPollingThread;

	public WebSocketProtocol(InputStream inputStream, OutputStream outputStream, MessageHandler messageHandler, HandshakeHandler handshakeHandler)
	{
		this.inputStream = new DataInputStream(inputStream);
		this.outputStream = new DataOutputStream(outputStream);
		this.messageHandler = messageHandler;
		this.handshakeHandler = handshakeHandler;
	}

	public void handleConnection()
	{
		ConnectionState connectionState = ConnectionState.NEW;

		while (true) {
			switch (connectionState) {
				case NEW:
					if (handshakeHandler.handle()) {
						connectionState = ConnectionState.ESTABLISHED;
						Thread polling = new Thread(new Runnable() {

							private boolean lastIccState;

							@Override
							public void run()
							{
								while (!Thread.interrupted() && !connectionClosed) {
									try {
										Thread.sleep(1000);
									}
									catch (InterruptedException e) {
										// Expected when peer closes socket
										BasicLogger.log("Sleeping of icc polling thread interrupted. " + e.getMessage(), LogLevel.INFO, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
										Thread.currentThread().interrupt();
									}
									try {
										if (messageHandler.isIccAvailable() != lastIccState) {
											byte[] statusMessage = statusMessageBytes(messageHandler);
											if (statusMessage == null) {
												// No protocol negotiated yet, so there is no message to report the
												// change in. The state is not remembered, so the change is sent
												// once a protocol is there.
												BasicLogger.log(
														"Card status changed while no IFD protocol is negotiated, no status message sent",
														LogLevel.DEBUG, new LogTag(BasicLogger.LOG_TAG_TAG_ID,
																PersoSimLogTags.REMOTE_IFD_TAG_ID));
											}
											else if (!connectionClosed) {
												// Skip a connection that is already gone: the session can end
												// between two checks, and a card change that cannot be reported
												// into a closed channel is not worth a log message.
												lastIccState = !lastIccState;
												writeFrame(createBasicFrame(Opcode.TEXT, statusMessage));
											}
										}
									}
									catch (RuntimeException e) {
										// A transient state of the connection must not kill the polling thread.
										// It is the only one reporting a card change.
										BasicLogger.logException("polling the card status failed", e, LogLevel.WARN);
									}
								}
							}
						});
						iccPollingThread = polling;
						polling.start();
					}

					break;
				case ESTABLISHED:
					Frame currentFrame = readFrame();

					if (currentFrame == null) {
						connectionState = ConnectionState.CLOSED;
						break;
					}

					if (currentFrame.getOpcode().isControl()) {
						BasicLogger.log("Handling control frame", LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
						connectionState = handleFrame(currentFrame);
					}
					else {
						if (joinedFrame == null) {
							if (!Opcode.CONTINUATION.equals(currentFrame.getOpcode())) {
								BasicLogger.log("Starting new joined frame", LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
								joinedFrame = currentFrame;
							}
							else {
								BasicLogger.log("Expected normal frame but got " + currentFrame.getOpcode().toString(), LogLevel.WARN,
										new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
							}
						}
						else {
							if (Opcode.CONTINUATION.equals(currentFrame.getOpcode())) {
								BasicLogger.log("Appending to joined frame", LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
								joinedFrame.appendFrame(currentFrame);
							}
							else {
								BasicLogger.log("Expected contination frame but got " + currentFrame.getOpcode().toString(), LogLevel.WARN,
										new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
							}
						}

						if (joinedFrame != null && joinedFrame.getFin()) {
							BasicLogger.log("Joined frame complete, handling now", LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
							final Frame frameToProcess = joinedFrame;
							joinedFrame = null;
							Thread handler = new Thread(() -> handleFrame(frameToProcess));
							handler.start();
						}
					}

					break;
				case CLOSED:
					shutdown();
					return;
				default:
					break;
			}
		}
	}

	private ConnectionState handleFrame(Frame curFrame)
	{
		switch (curFrame.getOpcode()) {
			case CLOSE:
				// Echo first two bytes on close (status code, see RFC6455 5.5.1)
				if (curFrame.getPayload().length > 2) {
					writeFrame(createBasicFrame(Opcode.CLOSE, new byte[] { curFrame.getPayload()[1], curFrame.getPayload()[2] }));

				}
				else {
					writeFrame(createBasicFrame(Opcode.CLOSE, new byte[0]));
				}
				return ConnectionState.CLOSED;
			case PING:
				writeFrame(createBasicFrame(Opcode.PONG, curFrame.getPayload()));
				return ConnectionState.ESTABLISHED;
			case TEXT:
				Frame responseFrame = handleTextFrame(curFrame);
				if (responseFrame != null) {
					writeFrame(responseFrame);
				}

				return ConnectionState.ESTABLISHED;
			default:
				BasicLogger.log("Got message with unhandled opcode: " + curFrame.toString(), LogLevel.WARN, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
				writeFrame(createBasicFrame(Opcode.CLOSE));
				return ConnectionState.CLOSED;
		}
	}

	/**
	 * @param messageHandler the handler asked for the message
	 * @return the IFD_STATUS message as UTF-8 bytes, or {@code null} while no IFD protocol has been negotiated
	 *         ({@code DefaultMessageHandler} has no protocol to build it with then)
	 */
	static byte[] statusMessageBytes(MessageHandler messageHandler) {
		String statusMessage = messageHandler == null ? null : messageHandler.getStatusMessage();
		return statusMessage == null ? null : statusMessage.getBytes(StandardCharsets.UTF_8);
	}

	private Frame createBasicFrame(Opcode opcode, byte[] payload)
	{
		Frame result = createBasicFrame(opcode);
		result.setPayload(payload);
		return result;
	}

	private Frame createBasicFrame(Opcode opcode)
	{
		Frame result = new Frame();
		result.setFin(true);
		result.setOpcode(opcode);
		return result;
	}

	private Frame handleTextFrame(Frame frame)
	{
		String message = messageHandler.message(new String(frame.getPayload(), StandardCharsets.UTF_8));

		if (message != null) {
			return createBasicFrame(Opcode.TEXT, message.getBytes(StandardCharsets.UTF_8));
		}
		return null;
	}

	/**
	 * Ends this connection's own threads and marks it as closed, so nothing writes into it afterwards.
	 * <p>
	 * Called when the state machine reaches {@code CLOSED} and by {@code WebsocketComm.stop()}. The comm closes the
	 * socket from the outside (this ends a pairing session, which closes right after it succeeded). Without this
	 * call the card-status polling thread would run into the dead channel and report the failure as an error.
	 */
	public void shutdown()
	{
		connectionClosed = true;
		Thread polling = iccPollingThread;
		if (polling != null) {
			polling.interrupt();
		}
	}

	private void writeFrame(Frame frame)
	{
		if (connectionClosed) {
			BasicLogger.log("Connection is closed, frame not written: " + frame, LogLevel.DEBUG,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
			return;
		}
		BasicLogger.log("Writing frame: " + frame, LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));

		StringBuilder logMessage = new StringBuilder();

		try {
			byte[] toWrite = frame.getHeaderBytes();
			BasicLogger.log("Frame header and length is: " + HexString.encode(toWrite), LogLevel.DEBUG, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
			outputStream.write(toWrite);
			outputStream.write(frame.getPayload());

			logMessage.append("Sent frame bytes: " + HexString.dump(Utils.concatByteArrays(toWrite, frame.getPayload())));
			BasicLogger.log(logMessage.toString(), LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));

		}
		catch (IOException e) {
			// The channel is unusable from here on, whatever the reason, so nothing else may write to it.
			connectionClosed = true;
			// A write that fails because the connection went away is the ordinary end of a session (the peer
			// closed, or our own side stopped the comm): that is a DEBUG line, not an error. Only a failure on
			// a channel nobody had closed is worth reporting.
			BasicLogger.logException("Writing a frame failed, the connection is gone", e, LogLevel.DEBUG,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		}
	}

	private Frame readFrame()
	{
		try {
			Frame result = new Frame();

			int header = inputStream.readUnsignedShort();

			boolean fin = (header & 0x8000) == 0x8000;
			boolean rsv1 = (header & 0x4000) == 0x4000;
			boolean rsv2 = (header & 0x2000) == 0x2000;
			boolean rsv3 = (header & 0x1000) == 0x1000;
			Opcode opcode = Opcode.forValue((header & 0xF00) >>> 8);

			boolean mask = (header & 0x80) == 0x80;

			long payloadLength = (header & 0x7F);

			if (payloadLength == 126) {
				payloadLength = inputStream.readUnsignedShort();
			}
			else if (payloadLength == 127) {
				payloadLength = inputStream.readLong();
			}

			byte[] maskingKey = new byte[4];

			if (mask) {
				int readMaskingKeyBytes = inputStream.read(maskingKey);
				if (readMaskingKeyBytes != 4) {
					throw new IllegalArgumentException("Masking key incomplete");
				}
			}

			StringBuilder logMessage = new StringBuilder();
			logMessage.append("Received Frame Header:" + System.lineSeparator() + "FIN: " + fin + System.lineSeparator() + "Opcode: " + opcode.toString() + System.lineSeparator() + "Mask: " + mask
					+ System.lineSeparator() + "Payload Length: " + payloadLength);
			BasicLogger.log(logMessage.toString(), LogLevel.DEBUG, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));

			// IMPL handle extension data

			int readBytes = 0;

			ByteArrayOutputStream payload = new ByteArrayOutputStream();

			while (readBytes < payloadLength) {
				byte current = inputStream.readByte();
				if (mask) {
					current = (byte) (current ^ maskingKey[readBytes % 4]);
				}
				readBytes++;
				payload.write(current);
			}

			logMessage = new StringBuilder();

			logMessage.append("Received frame payload bytes:" + System.lineSeparator());

			logMessage.append(HexString.dump(payload.toByteArray()));

			BasicLogger.log(logMessage.toString(), LogLevel.TRACE, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));

			result.setFin(fin);
			result.setRSV1(rsv1);
			result.setRSV2(rsv2);
			result.setRSV3(rsv3);
			result.setOpcode(opcode);
			result.setPayload(payload.toByteArray());

			return result;
		}
		catch (IOException e) {
			BasicLogger.logException("Reading and parsing a new frame failed", e, LogLevel.ERROR, new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		}
		return null;
	}

}
