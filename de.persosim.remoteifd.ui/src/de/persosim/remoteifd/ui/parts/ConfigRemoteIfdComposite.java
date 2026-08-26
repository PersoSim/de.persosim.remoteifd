package de.persosim.remoteifd.ui.parts;

import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.e4.ui.workbench.modeling.EPartService;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.globaltester.logging.BasicLogger;
import org.globaltester.logging.tags.LogLevel;
import org.globaltester.logging.tags.LogTag;

import de.persosim.driver.connector.ui.theme.ThemedMessageDialog;
import de.persosim.driver.connector.ui.checkers.CheckableTechnology;
import de.persosim.driver.connector.ui.checkers.ConnectionChecks;
import de.persosim.driver.connector.ui.checkers.ValidatedConfiguration;
import de.persosim.driver.connector.ui.checkers.ValidatedInput;
import de.persosim.driver.connector.ui.parts.ReaderPart;
import de.persosim.remoteifd.ui.Activator;
import de.persosim.remoteifd.ui.PreferenceConstants;
import de.persosim.simulator.checkers.FieldCheckResult.State;
import de.persosim.simulator.checkers.NotEmptyChecker;
import de.persosim.simulator.log.PersoSimLogTags;
import de.persosim.simulator.preferences.PersoSimPreferenceManager;
import de.persosim.websocket.HandshakeResultListener;
import de.persosim.websocket.RemoteIfdConfigManager;
import de.persosim.websocket.WebsocketComm;

public class ConfigRemoteIfdComposite extends Composite implements ValidatedConfiguration, CheckableTechnology {

	private static final String START_PAIRING_TEXT = "Start pairing";

	/** Title of the dialog reporting the pairing result: the technology, not the result itself. */
	private static final String PAIRING_DIALOG_TITLE = "Remote IFD";
	private static final String STOP_PAIRING_TEXT = "Stop pairing";

	private final ReaderPart readerPart;

	private WebsocketComm comm;
	private Text ifdName;
	private Table certificatesTable;
	private Spinner spinnerPIN;
	private Label pinInfo;
	private Button startPairing;

	private String pairingPINTooltip = "Enter the paring PIN for the IFD pairing process.";
	private String ifdNameTooltip = "Enter the IFD name for the IFD pairing process.";

	/** Validation of the IFD name. An invalid name is not stored in the preferences. */
	private ValidatedInput ifdNameValidation;
	/** Runs the pre-start checks of this technology. */
	private Button buttonCheck;
	/** Shows whether a paired device exists: green with one, red without. */
	private Label pairingStatus;
	/** Shows the interfaces the reader would be announced on, below {@link #pairingStatus}. */
	private Label announceStatus;
	/** Hides both result rows. Kept to be able to cancel a pending timer with it. */
	private final Runnable hideStatus = () -> {
		ValidatedInput.showMessage(pairingStatus, "", null);
		ValidatedInput.showMessage(announceStatus, "", null);
	};
	/** Notified when the validity of the shown configuration may have changed. */
	private Runnable validationListener;

	public ConfigRemoteIfdComposite(Composite parent, int style, EPartService partService, ReaderPart readerPart) {
		super(parent, style);
		this.readerPart = readerPart;

		setLayout(new GridLayout(2, false));
		createContents(this);
		refreshTable(certificatesTable);
	}

	private void createContents(Composite container) {
		certificatesTable = new Table(container, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
		GridData layoutData = new GridData();
		layoutData.horizontalSpan = 2;
		layoutData.grabExcessHorizontalSpace = true;
		layoutData.grabExcessVerticalSpace = true;
		layoutData.horizontalAlignment = SWT.FILL;
		layoutData.verticalAlignment = SWT.FILL;
		layoutData.minimumHeight = 200;
		layoutData.minimumWidth = 400;
		certificatesTable.setLayoutData(layoutData);

		TableColumn colName = new TableColumn(certificatesTable, SWT.RIGHT);
		colName.setText("UDName");
		TableColumn colCert = new TableColumn(certificatesTable, SWT.RIGHT);
		colCert.setText("Certificate");

		Menu menu = new Menu(certificatesTable);
		certificatesTable.setMenu(menu);

		MenuItem delete = new MenuItem(menu, SWT.PUSH);
		delete.setText("Delete certificate");

		startPairing = new Button(container, SWT.NONE);
		startPairing.setText(START_PAIRING_TEXT);
		startPairing.setToolTipText("Start pairing the reader.");

		GridData ifdNameLabelLayoutData = new GridData(SWT.BEGINNING, SWT.CENTER, false, false);
		ifdNameLabelLayoutData.minimumWidth = 80;
		startPairing.setLayoutData(ifdNameLabelLayoutData);

		pinInfo = new Label(container, SWT.NONE);
		pinInfo.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));

		Label pinLabel = new Label(container, SWT.NONE);
		pinLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
		pinLabel.setText("Pairing PIN:");
		pinLabel.setToolTipText(pairingPINTooltip);

		spinnerPIN = new Spinner(container, SWT.BORDER);
		spinnerPIN.setToolTipText(pairingPINTooltip);
		spinnerPIN.setToolTipText("4-digit pairing PIN. If necessary, leading zeros will be prepended.");
		spinnerPIN.setMinimum(0000);
		spinnerPIN.setMaximum(9999);
		spinnerPIN.setTextLimit(4);
		spinnerPIN.setSelection(1234);

		Label ifdNameLabel = new Label(container, SWT.NONE);
		ifdNameLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
		ifdNameLabel.setText("IFD name:");
		ifdNameLabel.setToolTipText(ifdNameTooltip);

		ifdName = new Text(container, SWT.BORDER);

		String readerNameFromPrefs = PersoSimPreferenceManager
				.getPreference(PreferenceConstants.READER_NAME_PREFERENCE);
		if (readerNameFromPrefs == null) {
			readerNameFromPrefs = "PersoSim";
			try {
				readerNameFromPrefs += "_" + InetAddress.getLocalHost().getHostName();
			} catch (UnknownHostException e) {
				// display only
			}
		}

		ifdName.setText(readerNameFromPrefs);
		// Do not grab vertically: otherwise this row absorbs the panel's free height and the validation
		// message below the field ends up separated from it.
		ifdName.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		ifdName.setEnabled(true);
		ifdName.setToolTipText(ifdNameTooltip);

		// One empty cell for the label column, so the message starts below the IFD name field. Spacer
		// and message leave the layout together, otherwise the following cells would shift while hidden.
		// A misconfigured technology is an error, not a warning: the simulation cannot be started with it.
		ifdNameValidation = ValidatedInput.bind(ifdName,
				new NotEmptyChecker("An IFD name is required.", State.ERROR))
				.withMessageLabel(ValidatedInput.createMessageLabel(container, 1, 1));

		ifdName.addModifyListener(e -> {
			if (ifdNameValidation.isValid()) {
				PersoSimPreferenceManager.storePreference(PreferenceConstants.READER_NAME_PREFERENCE,
						ifdName.getText());
			}
		});

		// "Check" for what can be established before starting: a paired device and a network interface to
		// announce on. PersoSim itself is the server here (a free TCP port is picked at start), so there is
		// no port to probe.
		buttonCheck = new Button(container, SWT.PUSH);
		buttonCheck.setText("Check");
		buttonCheck.setToolTipText("Check whether a paired device exists and where the reader would be announced.");
		GridData checkData = new GridData(SWT.RIGHT, SWT.CENTER, false, false);
		checkData.horizontalSpan = 2;
		buttonCheck.setLayoutData(checkData);
		buttonCheck.addListener(SWT.Selection, e -> runChecks());

		// The two results, one below the other, aligned with the field column.
		pairingStatus = ValidatedInput.createMessageLabel(container, 1, 1);
		announceStatus = ValidatedInput.createMessageLabel(container, 1, 1);

		delete.addSelectionListener(new SelectionListener() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				int selectedItemIndex = certificatesTable.getSelectionIndex();
				if (selectedItemIndex == -1)
					return;
				TableItem selectedItem = certificatesTable.getItem(selectedItemIndex);
				Object selectedItemData = selectedItem.getData();
				if (selectedItemData instanceof Map.Entry certEntry && certEntry.getKey() instanceof Certificate cert) {
					Activator.getRemoteIfdConfig().deletePairedCertificate(cert);
					refreshTable(certificatesTable);
				}
			}

			@Override
			public void widgetDefaultSelected(SelectionEvent e) {
				// nothing to do
			}
		});

		startPairing.addSelectionListener(new SelectionListener() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				if (pinInfo.getText().isEmpty()) {
					startPairing.setText(STOP_PAIRING_TEXT);

					String pairingCode = String.format("%04d", spinnerPIN.getSelection());
					createCommObject(pairingCode);
					if (comm.isRunning())
						comm.stop();
					// This comm is started here and not through IfdConnector.connect, which would set
					// the PCSC listeners. Without them the connected app gets IFD_NOT_SUPPORTED for every
					// PCSC call (e.g. when asking for the reader's PACE capabilities), so attach them.
					readerPart.attachPcscListeners(comm);
					comm.start();
					pinInfo.setText("Pairing is active with PIN: " + pairingCode);
					ifdName.setEnabled(false);
					layout(true, true);
				} else {
					stopPairing();
				}
			}

			@Override
			public void widgetDefaultSelected(SelectionEvent e) {
				// nothing to do
			}
		});
	}

	private void stopPairing() {
		if (comm != null) {
			comm.stop();
		}
		startPairing.setText(START_PAIRING_TEXT);
		pinInfo.setText("");
		ifdName.setEnabled(true);
		layout(true, true);
	}

	private void createCommObject(String pairingCode) {
		WebsocketComm.setHaveToCreateNewInstance(true);
		comm = WebsocketComm.getInstance(pairingCode, Activator.getRemoteIfdConfig(), new HandshakeResultListener() {
			@Override
			public void onHandshakeFinished(boolean success) {
				Display.getDefault().asyncExec(() -> {
					// The application's own dialog, so the result follows the colour scheme and has English
					// buttons like every other message. The title names the technology, the message the
					// result. Repeating the result in the title would only make the window wider.
					String pairingResult = success ? "Pairing successful" : "Pairing failed";
					if (success) {
						ThemedMessageDialog.openInformation(getShell(), PAIRING_DIALOG_TITLE, pairingResult);
					} else {
						ThemedMessageDialog.openError(getShell(), PAIRING_DIALOG_TITLE, pairingResult);
					}

					refreshTable(certificatesTable);
					startPairing.setText(START_PAIRING_TEXT);
					pinInfo.setText("");
					ifdName.setEnabled(true);
				});
			}

			@Override
			public void onConnectionClosed() {
				// BasicLogger.log("Connection closed", LogLevel.TRACE);
			}
		});
	}

	/**
	 * Runs the checks of the "Check" button. Unlike the other technologies there is no port to probe
	 * (PersoSim is the server here and picks a free port when it starts), so the two preconditions for a
	 * session are checked:
	 * <ul>
	 * <li>Pairing: without a paired certificate {@code DefaultHandshaker} rejects every normal
	 * connection, so only pairing itself would be possible.</li>
	 * <li>Announcement: the {@code Announcer} broadcasts on the local interfaces. Without a
	 * broadcast-capable one up and running the app never sees the reader.</li>
	 * </ul>
	 * Both results are shown one below the other in their own colour and disappear after
	 * {@value ConnectionChecks#STATUS_TIMEOUT_MS} ms. Pressing again clears them and checks anew. Neither
	 * check can prove that the app is in the same subnet or that a firewall lets the traffic through.
	 */
	private void runChecks() {
		checkTechnology(false);
	}

	@Override
	public boolean checkTechnology(boolean keepMessagesOnFailure) {
		getDisplay().timerExec(-1, hideStatus);
		hideStatus.run();

		RemoteIfdConfigManager config = Activator.getRemoteIfdConfig();
		boolean pairedOk = false;
		if (config == null) {
			ConnectionChecks.showResult(pairingStatus, "Cannot read the pairing store.", false, logTag());
		} else {
			int paired = config.getPairedCertificates().size();
			pairedOk = paired > 0;
			ConnectionChecks.showResult(pairingStatus,
					paired == 0 ? "No paired device: pair a device before starting the simulation."
							: paired + (paired == 1 ? " paired device available." : " paired devices available."),
					pairedOk, logTag());
		}

		List<String> broadcasts = broadcastAddresses();
		ConnectionChecks.showResult(announceStatus,
				broadcasts.isEmpty() ? "No network interface to announce the reader on."
						: "Announcing on " + String.join(", ", broadcasts) + ".",
				!broadcasts.isEmpty(), logTag());

		boolean allOk = pairedOk && !broadcasts.isEmpty();
		if (!keepMessagesOnFailure || allOk) {
			getDisplay().timerExec(ConnectionChecks.STATUS_TIMEOUT_MS, hideStatus);
		}
		return allOk;
	}

	/** @return the log tag of this technology, so a check result is filed under Remote IFD. */
	private static LogTag logTag() {
		return new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID);
	}

	/**
	 * @return the broadcast addresses the announcement would reach, as "&lt;interface&gt;
	 *         &lt;broadcast&gt;", or empty when no interface is up and broadcast-capable
	 */
	private static List<String> broadcastAddresses() {
		List<String> found = new ArrayList<>();
		try {
			for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
				if (nic.isLoopback() || !nic.isUp()) {
					continue;
				}
				for (InterfaceAddress address : nic.getInterfaceAddresses()) {
					if (address.getBroadcast() != null) {
						found.add(nic.getName() + " " + address.getBroadcast().getHostAddress());
					}
				}
			}
		} catch (SocketException e) {
			BasicLogger.logException("Cannot list the network interfaces for the announcement", e, LogLevel.INFO,
					new LogTag(BasicLogger.LOG_TAG_TAG_ID, PersoSimLogTags.REMOTE_IFD_TAG_ID));
		}
		return found;
	}

	protected void refreshTable(Table certificatesTable) {
		if (certificatesTable == null || certificatesTable.isDisposed())
			return;

		certificatesTable.removeAll();

		RemoteIfdConfigManager configManager = Activator.getRemoteIfdConfig();
		Map<Certificate, String> certs = configManager.getPairedCertificates();
		for (Map.Entry<Certificate, String> cert : certs.entrySet()) {
			TableItem item = new TableItem(certificatesTable, SWT.NONE);
			String udName = cert.getValue();
			String certDescription = "";
			if (cert instanceof X509Certificate x509cert) {
				certDescription += x509cert.getSubjectX500Principal();
			} else {
				certDescription = Integer.toHexString(cert.hashCode());
			}
			item.setText(new String[] { udName, certDescription });
			item.setData(cert);
		}

		certificatesTable.getColumn(0).pack();
		certificatesTable.getColumn(1).pack();
	}

	public void disposePairing() {
		stopPairing();
	}

	@Override
	public State getConfigurationState() {
		return ifdNameValidation == null ? State.OK : ifdNameValidation.getState();
	}

	@Override
	public void setValidationListener(Runnable listener) {
		this.validationListener = listener;
		if (ifdNameValidation != null) {
			ifdNameValidation.setValidationListener(this::notifyValidationListener);
		}
	}

	private void notifyValidationListener() {
		if (validationListener != null) {
			validationListener.run();
		}
	}
}
