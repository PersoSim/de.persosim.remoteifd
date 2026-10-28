package de.persosim.websocket;

import java.util.List;

import de.persosim.driver.connector.IfdComm;
import de.persosim.driver.connector.pcsc.PcscListener;

/**
 * Stands in for the comms of VSmartcard and CL Verify A, which need a peer of their own (vpcd, the CL Verify
 * hardware). It only records whether it runs, which is enough for a test that switches through these technologies
 * and back.
 */
public class StubComm implements IfdComm {

	private final String name;
	private volatile boolean running;

	public StubComm(String name) {
		this.name = name;
	}

	@Override
	public void start() {
		running = true;
	}

	@Override
	public void stop() {
		running = false;
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	@Override
	public void setListeners(List<PcscListener> listeners) {
		// no PC/SC calls reach a stub
	}

	@Override
	public void reset() {
		running = false;
	}

	@Override
	public String getName() {
		return name;
	}

	@Override
	public String getUserString() {
		return name + " stub";
	}
}
