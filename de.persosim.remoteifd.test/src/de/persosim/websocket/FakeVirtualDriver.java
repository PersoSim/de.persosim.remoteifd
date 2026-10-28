package de.persosim.websocket;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import de.persosim.driver.connector.IfdInterface;
import de.persosim.driver.connector.UnsignedInteger;
import de.persosim.driver.connector.VirtualDriverComm;

/**
 * The native PC/SC driver as {@code VirtualDriverComm} sees it, on {@link VirtualDriverComm#DEFAULT_PORT}: it
 * answers the opening and the closing handshake and counts the connections that are open after a completed opening
 * handshake (one per running Virtual PCSC Driver comm). It sends no PC/SC call.
 */
public class FakeVirtualDriver implements AutoCloseable {

	private final ServerSocket server;
	private final AtomicInteger openSessions = new AtomicInteger();
	private final Thread acceptor;

	public FakeVirtualDriver() throws IOException {
		server = new ServerSocket(VirtualDriverComm.DEFAULT_PORT);
		acceptor = new Thread(this::accept, "FakeVirtualDriver");
		acceptor.setDaemon(true);
		acceptor.start();
	}

	/** @return how many connections completed the opening handshake and are still open */
	public int openSessions() {
		return openSessions.get();
	}

	private void accept() {
		while (!server.isClosed()) {
			try {
				Socket connection = server.accept();
				Thread handler = new Thread(() -> serve(connection), "FakeVirtualDriver-connection");
				handler.setDaemon(true);
				handler.start();
			} catch (IOException e) {
				return;
			}
		}
	}

	private void serve(Socket connection) {
		boolean open = false;
		try (Socket socket = connection;
				BufferedReader in = new BufferedReader(
						new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
				PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII)) {
			String hello = in.readLine();
			if (hello == null) {
				return; // the connectivity probe of the VirtualDriverComm constructor
			}
			out.println(IfdInterface.MESSAGE_IFD_HELLO.getAsHexString() + IfdInterface.MESSAGE_DIVIDER
					+ new UnsignedInteger(1).getAsHexString());
			String mode = in.readLine();
			if (!IfdInterface.MESSAGE_ICC_DONE.getAsHexString().equals(mode)) {
				return; // a closing handshake
			}
			open = true;
			openSessions.incrementAndGet();
			while (in.readLine() != null) {
				// the comm sends nothing unless asked, so wait for it to close the connection
			}
		} catch (IOException e) {
			// the comm closed the connection
		} finally {
			if (open) {
				openSessions.decrementAndGet();
			}
		}
	}

	@Override
	public void close() throws IOException {
		server.close();
	}
}
