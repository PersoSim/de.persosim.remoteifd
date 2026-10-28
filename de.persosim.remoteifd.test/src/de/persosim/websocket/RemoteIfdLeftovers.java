package de.persosim.websocket;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/** What a stopped remote IFD comm must not leave behind: its threads and its listening port. */
public final class RemoteIfdLeftovers {

	private static final long WAIT_MS = 5000;
	private static final long POLL_MS = 50;

	private RemoteIfdLeftovers() {
	}

	/** @return the names of the comm's server and announcer threads that are still alive */
	public static List<String> commThreads() {
		List<String> alive = new ArrayList<>();
		for (Thread thread : Thread.getAllStackTraces().keySet()) {
			if (thread.isAlive() && thread.getName().startsWith("WebsocketComm")) {
				alive.add(thread.getName());
			}
		}
		return alive;
	}

	/**
	 * Waits at most {@value #WAIT_MS} ms until the comm has ended, by itself or after {@link WebsocketComm#stop()}:
	 * not running, and no thread of it alive.
	 *
	 * @return {@code true} if it has ended
	 */
	public static boolean awaitEnded(WebsocketComm comm) throws InterruptedException {
		long deadline = System.currentTimeMillis() + WAIT_MS;
		while (System.currentTimeMillis() < deadline) {
			if (!comm.isRunning() && commThreads().isEmpty()) {
				return true;
			}
			Thread.sleep(POLL_MS);
		}
		return false;
	}

	/** Waits until a just started comm listens, for at most {@value #WAIT_MS} ms; -1 if it never does. */
	public static int awaitPort(WebsocketComm comm) throws InterruptedException {
		long deadline = System.currentTimeMillis() + WAIT_MS;
		while (System.currentTimeMillis() < deadline) {
			int port = comm.getLocalPort();
			if (port > 0) {
				return port;
			}
			Thread.sleep(POLL_MS);
		}
		return -1;
	}

	/** @return {@code true} if something still accepts connections on the given local port */
	public static boolean listens(int port) {
		try (Socket socket = new Socket()) {
			socket.connect(new InetSocketAddress("127.0.0.1", port), 500);
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
