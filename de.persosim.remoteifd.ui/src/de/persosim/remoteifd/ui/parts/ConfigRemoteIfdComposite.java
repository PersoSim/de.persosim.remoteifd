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

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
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
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.globaltester.logging.BasicLogger;
import org.globaltester.logging.tags.LogLevel;
import org.globaltester.logging.tags.LogTag;

import de.persosim.driver.connector.ui.checkers.CheckableTechnology;
import de.persosim.driver.connector.ui.checkers.ConnectionChecks;
import de.persosim.driver.connector.ui.checkers.ValidatedConfiguration;
import de.persosim.driver.connector.ui.checkers.ValidatedInput;
import de.persosim.driver.connector.ui.parts.ReaderPart;
import de.persosim.driver.connector.ui.theme.ThemedMessageDialog;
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

	/** So the name column stays visible even with an empty list, in pixels. */
	private static final int MIN_NAME_COLUMN_WIDTH = 90;

	/** What the PIN field says about itself. */
	private static final String PAIRING_PIN_TOOLTIP = "4-digit pairing PIN. If necessary, leading zeros will be prepended.";

	/** How many digits the pairing PIN has. */
	private static final int PAIRING_PIN_DIGITS = 4;

	/** The pairing PIN a fresh panel offers. */
	private static final int DEFAULT_PAIRING_PIN = 1234;

	/** The lowest and the highest pairing PIN. A step never leaves this range. */
	private static final int MIN_PAIRING_PIN = 0;
	private static final int MAX_PAIRING_PIN = 9999;

	/** How wide one of the two step buttons is, in pixels. The platform keeps its own minimum. */
	private static final int STEP_BUTTON_WIDTH = 22;

	/** What a field needs beyond its digits: the border, the caret and a little air, in pixels. */
	private static final int DIGIT_FIELD_PADDING = 16;

	/** So the certificate column never disappears entirely, in pixels. */
	private static final int MIN_CERTIFICATE_COLUMN_WIDTH = 60;

	/** {@code true} while the column widths are being distributed, so that cannot re-enter itself. */
	private boolean layoutingColumns;

	/** The table width the columns were last distributed for. A resize to the same width changes nothing. */
	private int lastColumnLayoutWidth = -1;

	private final ReaderPart readerPart;

	private WebsocketComm comm;
	private Text ifdName;
	private Table certificatesTable;
	/** The pairing PIN, entered digit by digit and stepped by the two arrow buttons next to it. */
	private Text pinText;
	private Label pinInfo;

	/** The entry the context menu was opened over; {@code null} while it was not opened over one. */
	private TableItem certificateUnderCursor;
	private Button startPairing;

	private String pairingPINTooltip = "Enter the paring PIN for the IFD pairing process.";
	private String ifdNameTooltip = "Enter the IFD name for the IFD pairing process.";

	/** Validation of the IFD name. An invalid name is not stored in the preferences. */
	private ValidatedInput ifdNameValidation;
	/** Shows whether a paired device exists: green with one, red without. */
	private Label pairingStatus;
	/** Shows the interfaces the reader would be announced on, below {@link #pairingStatus}. */
	private Label announceStatus;
	/** Hides both result rows. Kept to be able to cancel a pending timer with it. */
	private final Runnable hideStatus = () -> {
		ValidatedInput.showMessage(pairingStatus, "", null);
		ValidatedInput.showMessage(announceStatus, "", null);
	};
	/** Notified with the verdict of every check that ran, see {@link CheckableTechnology}. */
	private java.util.function.Consumer<Boolean> checkResultListener;

	/** Notified when the validity of the shown configuration may have changed. */
	private Runnable validationListener;

	public ConfigRemoteIfdComposite(Composite parent, int style, ReaderPart readerPart) {
		super(parent, style);
		this.readerPart = readerPart;

		// Three columns: the caption, its field, and the button that belongs to the row - "Start pairing" next
		// to the pairing PIN, "Check" next to the IFD name. Both buttons sit in the same (right-aligned)
		// column, so their right edges line up.
		GridLayout layout = new GridLayout(3, false);
		// The two rows sit closer together than the default 5 px. The rest of the former gap was the pairing
		// info between them, which now only takes room while it says something (see setPinInfo).
		layout.verticalSpacing = 3;
		setLayout(layout);
		createContents(this);
		refreshTable(certificatesTable);
	}

	/**
	 * Shows (or clears) what the running pairing reports, in the row below the PIN.
	 * <p>
	 * An empty label is still a line high, and that line was most of the gap between the two rows. The row
	 * therefore only takes room while it says something: a control with {@code exclude} is skipped by the
	 * layout entirely.
	 *
	 * @param text what to show. Empty or {@code null} takes the row out of the layout again
	 */
	private void setPinInfo(String text) {
		if (pinInfo == null || pinInfo.isDisposed()) {
			return;
		}
		String shown = text == null ? "" : text;
		pinInfo.setText(shown);
		boolean visible = !shown.isEmpty();
		if (pinInfo.getLayoutData() instanceof GridData data && data.exclude == visible) {
			data.exclude = !visible;
			pinInfo.setVisible(visible);
			layout(true, true);
		}
	}

	/**
	 * One of the two buttons that step the pairing PIN, as high as the field next to it.
	 *
	 * @param direction
	 *            {@link SWT#UP} or {@link SWT#DOWN}, which arrow the button shows
	 * @param step
	 *            what a press adds to the PIN
	 */
	private void createStepButton(Composite parent, int direction, int step) {
		Button button = new Button(parent, SWT.ARROW | direction);
		button.setToolTipText(step > 0 ? "One higher." : "One lower.");
		GridData data = new GridData(SWT.BEGINNING, SWT.FILL, false, true);
		data.widthHint = STEP_BUTTON_WIDTH;
		button.setLayoutData(data);
		button.addListener(SWT.Selection, event -> stepPairingPin(step));
	}

	/** Steps the shown PIN and leaves the caret behind the value, as entering it would. */
	private void stepPairingPin(int step) {
		pinText.setText(String.valueOf(stepped(pairingPin(), step)));
		pinText.setSelection(pinText.getCharCount());
	}

	/** The shown pairing PIN as a number. */
	private int pairingPin() {
		return pairingPinOf(pinText.getText());
	}

	/**
	 * The PIN a field content stands for: its digits as a number, an empty or unreadable content as
	 * {@link #MIN_PAIRING_PIN}.
	 */
	static int pairingPinOf(String text) {
		if (text == null || text.isBlank() || !isDigitsOnly(text.strip())) {
			return MIN_PAIRING_PIN;
		}
		return stepped(Integer.parseInt(text.strip()), 0);
	}

	/** What a step yields, never leaving the range the PIN has. */
	static int stepped(int value, int step) {
		return Math.max(MIN_PAIRING_PIN, Math.min(MAX_PAIRING_PIN, value + step));
	}

	/** Whether a text consists of digits only. The empty text does (that is a deletion). */
	static boolean isDigitsOnly(String text) {
		for (int index = 0; index < text.length(); index++) {
			if (!Character.isDigit(text.charAt(index))) {
				return false;
			}
		}
		return true;
	}

	/** The width a field needs for its digits, computed with the font the field draws with. */
	private static int digitFieldWidth(Text field) {
		GC gc = new GC(field);
		try {
			gc.setFont(field.getFont());
			return gc.textExtent("0".repeat(PAIRING_PIN_DIGITS)).x + DIGIT_FIELD_PADDING;
		} finally {
			gc.dispose();
		}
	}


	private void createContents(Composite container) {
		certificatesTable = new Table(container, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
		GridData layoutData = new GridData();
		layoutData.horizontalSpan = 3;
		layoutData.grabExcessHorizontalSpace = true;
		layoutData.grabExcessVerticalSpace = true;
		layoutData.horizontalAlignment = SWT.FILL;
		layoutData.verticalAlignment = SWT.FILL;
		layoutData.minimumHeight = 200;
		layoutData.minimumWidth = 400;
		certificatesTable.setLayoutData(layoutData);

		// Both columns left-aligned, explicitly on every platform: each value starts at its column's left
		// edge, so the subject line starts right after the name and does not leave a gap in the middle.
		// SWT draws the first column of a table left-aligned regardless, but declaring it for both keeps
		// the declarations consistent with what the table does.
		TableColumn colName = new TableColumn(certificatesTable, SWT.LEFT);
		colName.setText("UDName");
		TableColumn colCert = new TableColumn(certificatesTable, SWT.LEFT);
		colCert.setText("Certificate");

		// The rest of the width belongs to the certificate column, so the split follows a resize, but only
		// when the width changed, so a resize caused by our own widths does not trigger another
		// distribution.
		certificatesTable.addListener(SWT.Resize, e -> {
			if (certificatesTable.getClientArea().width != lastColumnLayoutWidth) {
				layoutColumns();
			}
		});

		Menu menu = new Menu(certificatesTable);
		certificatesTable.setMenu(menu);

		MenuItem delete = new MenuItem(menu, SWT.PUSH);
		delete.setText("Delete certificate");

		// The menu belongs to a row, not to the table: it is only offered where the pointer is over
		// an entry (below the last one there is nothing to delete), and it deletes that entry, not
		// the current selection.
		certificatesTable.addListener(SWT.MenuDetect, event -> {
			certificateUnderCursor = certificatesTable
					.getItem(certificatesTable.toControl(event.x, event.y));
			if (certificateUnderCursor == null) {
				event.doit = false;
				return;
			}
			// Selecting it as well, so it is visible which entry the menu is about.
			certificatesTable.setSelection(certificateUnderCursor);
		});

		Label pinLabel = new Label(container, SWT.NONE);
		pinLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
		pinLabel.setText("Pairing PIN:");
		pinLabel.setToolTipText(pairingPINTooltip);

		// A field with two arrow buttons of our own, not a platform Spinner: the Spinner's up/down strip is
		// drawn by the platform and does not react to clicks on every desktop (the same widget steps on the
		// GTK X11 backend and stays put on Wayland, the default of current Linux desktops). An ordinary
		// button works everywhere. Value semantics match the Spinner: whole numbers from 0 to 9999, at most
		// four digits, leading zeros prepended where the PIN is used.
		Composite pinEntry = new Composite(container, SWT.NONE);
		pinEntry.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
		GridLayout pinLayout = new GridLayout(3, false);
		pinLayout.marginWidth = 0;
		pinLayout.marginHeight = 0;
		pinLayout.horizontalSpacing = 0;
		pinEntry.setLayout(pinLayout);

		pinText = new Text(pinEntry, SWT.BORDER);
		pinText.setToolTipText(PAIRING_PIN_TOOLTIP);
		pinText.setTextLimit(PAIRING_PIN_DIGITS);
		pinText.setText(String.valueOf(DEFAULT_PAIRING_PIN));
		// The field and both buttons are one block: they share the row's height, so none of them stands out.
		GridData pinTextData = new GridData(SWT.BEGINNING, SWT.FILL, false, true);
		pinTextData.widthHint = digitFieldWidth(pinText);
		pinText.setLayoutData(pinTextData);
		// Digits only, so what is entered can always be read as a number.
		pinText.addListener(SWT.Verify, event -> event.doit = isDigitsOnly(event.text));
		// What the platform's spin button offered on the keyboard.
		pinText.addListener(SWT.KeyDown, event -> {
			if (event.keyCode == SWT.ARROW_UP) {
				stepPairingPin(1);
			} else if (event.keyCode == SWT.ARROW_DOWN) {
				stepPairingPin(-1);
			}
		});

		createStepButton(pinEntry, SWT.DOWN, -1);
		createStepButton(pinEntry, SWT.UP, 1);

		// The button of the pairing row, in the same column as "Check" below it and right-aligned like it.
		startPairing = new Button(container, SWT.NONE);
		startPairing.setText(START_PAIRING_TEXT);
		startPairing.setToolTipText("Start pairing the reader.");
		GridData startPairingData = new GridData(SWT.RIGHT, SWT.CENTER, false, false);
		startPairingData.minimumWidth = 80;
		startPairing.setLayoutData(startPairingData);

		// Progress of the running pairing, in a row of its own below the PIN. It spans all three columns,
		// so the row consists of exactly *one* control: a control with `exclude` is skipped by the layout
		// entirely, and a second control in the same row (a spacer) would shift every following cell by a
		// column and push "Check" alone into a third row.
		pinInfo = new Label(container, SWT.NONE);
		GridData pinInfoData = new GridData(SWT.FILL, SWT.CENTER, true, false);
		pinInfoData.horizontalSpan = 3;
		pinInfo.setLayoutData(pinInfoData);
		setPinInfo(""); // empty for now, so the row takes no room at all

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

		// "Check" for what can be established before starting: a paired device and a network interface to
		// announce on. PersoSim itself is the server here (a free TCP port is picked at start), so there is
		// no port to probe. It sits in the IFD name's row, right-aligned at the edge the pairing button
		// follows.
		Button buttonCheck = new Button(container, SWT.PUSH);
		buttonCheck.setText("Check");
		buttonCheck.setToolTipText("Check whether a paired device exists and where the reader would be announced.");
		buttonCheck.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
		buttonCheck.addListener(SWT.Selection, e -> runChecks());

		// One empty cell for the label column, so the message starts below the IFD name field. Spacer
		// and message leave the layout together, otherwise the following cells would shift while hidden.
		// A misconfigured technology is an error, not a warning: the simulation cannot be started with it.
		ifdNameValidation = ValidatedInput.bind(ifdName,
				new NotEmptyChecker("An IFD name is required.", State.ERROR))
				.withMessageLabel(ValidatedInput.createMessageLabel(container, 1, 2));

		ifdName.addModifyListener(e -> {
			if (ifdNameValidation.isValid()) {
				PersoSimPreferenceManager.storePreference(PreferenceConstants.READER_NAME_PREFERENCE,
						ifdName.getText());
			}
		});

		// The two results, one below the other, aligned with the field column.
		pairingStatus = ValidatedInput.createMessageLabel(container, 1, 2);
		announceStatus = ValidatedInput.createMessageLabel(container, 1, 2);

		delete.addSelectionListener(new SelectionListener() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				// The entry the menu was opened over (see the MenuDetect listener above), so what is deleted
				// is what the user pointed at.
				TableItem selectedItem = certificateUnderCursor;
				if (selectedItem == null || selectedItem.isDisposed()) {
					return;
				}
				Object selectedItemData = selectedItem.getData();
				if (selectedItemData instanceof Map.Entry<?, ?> entry && entry.getKey() instanceof Certificate cert) {
					Activator.getRemoteIfdConfig().deletePairedCertificate(cert);
					certificateUnderCursor = null;
					refreshTable(certificatesTable);
					// Deleting the last paired device makes the technology unusable: the reverse of the
					// same state change.
					recheckAfterStateChange();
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

					String pairingCode = String.format("%04d", pairingPin());
					createCommObject(pairingCode);
					if (comm.isRunning())
						comm.stop();
					// This comm is started here and not through IfdConnector.connect, which would set
					// the PCSC listeners. Without them the connected app gets IFD_NOT_SUPPORTED for every
					// PCSC call (e.g. when asking for the reader's PACE capabilities), so attach them.
					readerPart.attachPcscListeners(comm);
					comm.start();
					setPinInfo("Pairing is active with PIN: " + pairingCode);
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
		setPinInfo("");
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
					setPinInfo("");
					ifdName.setEnabled(true);
					// A newly paired device resolves what a failed check complained about: judge again and
					// notify the flow bar so the technology step is not left marked.
					recheckAfterStateChange();
				});
			}

			@Override
			public void onConnectionClosed() {
				// Connection closed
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
			String message;
			if (paired == 0) {
				message = "No paired device: pair a device before starting the simulation.";
			} else if (paired == 1) {
				message = "1 paired device available.";
			} else {
				message = paired + " paired devices available.";
			}
			ConnectionChecks.showResult(pairingStatus, message, pairedOk, logTag());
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
		reportCheckResult(allOk);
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
			if (cert.getKey() instanceof X509Certificate x509cert) {
				certDescription += x509cert.getSubjectX500Principal();
			} else {
				certDescription = Integer.toHexString(cert.hashCode());
			}
			item.setText(new String[] { udName, certDescription });
			item.setData(cert);
		}

		layoutColumns();
	}

	/**
	 * Splits the table between its two columns: a quarter for the name, three quarters for the certificate.
	 * <p>
	 * Called after every refresh and on every resize, because the table has no width at all while it is being
	 * built.
	 */
	private void layoutColumns() {
		if (certificatesTable == null || certificatesTable.isDisposed()
				|| certificatesTable.getColumnCount() < 2 || layoutingColumns) {
			// Re-entrant: setting a width can make the horizontal scroll bar appear or disappear, which
			// changes the client area and causes another resize. Without this guard the two feed each
			// other and the window never comes to rest.
			return;
		}
		layoutingColumns = true;
		try {
			TableColumn name = certificatesTable.getColumn(0);
			TableColumn certificate = certificatesTable.getColumn(1);
			// No pack(): the widths are a fixed share of the table, not of the content. Packing would set a
			// column to its content width, the two together would exceed the table, the horizontal scroll bar
			// would appear, and the resulting resize would start the whole thing again.
			int available = certificatesTable.getClientArea().width;
			int[] widths = columnWidths(available);
			name.setWidth(widths[0]);
			certificate.setWidth(widths[1]);
			lastColumnLayoutWidth = available;
		} finally {
			layoutingColumns = false;
		}
	}

	/**
	 * The rule behind {@link #layoutColumns()} - without widgets, so it can be checked on its own.
	 *
	 * @param available the table's client width; 0 while the table has no size yet
	 * @return the two widths: a quarter of the table for the name column, the remaining three quarters for the
	 *         certificate column. Together they are exactly {@code available}, so this distribution cannot
	 *         make a scroll bar appear
	 */
	static int[] columnWidths(int available) {
		if (available <= 0) {
			// No size yet. The resize that follows does the real work.
			return new int[] { MIN_NAME_COLUMN_WIDTH, MIN_CERTIFICATE_COLUMN_WIDTH };
		}
		int nameWidth = available / 4;
		// The rest, not another quarter calculation: the two together are then exactly the table's width, so
		// this distribution can never make the horizontal scroll bar appear.
		return new int[] { nameWidth, available - nameWidth };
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

	@Override
	public void setCheckResultListener(java.util.function.Consumer<Boolean> listener) {
		this.checkResultListener = listener;
	}

	/** Hands the verdict of a check that just ran to whoever asked for it (the wizard's flow bar). */
	private void reportCheckResult(boolean ready) {
		if (checkResultListener != null) {
			checkResultListener.accept(ready);
		}
	}

	/**
	 * Runs the checks again because something changed that they judge: a device was paired, or a paired
	 * certificate was deleted. Without this a mark set by a failed start check would stay until the next
	 * start attempt, however the user fixed the cause.
	 */
	private void recheckAfterStateChange() {
		if (isDisposed() || pairingStatus == null || pairingStatus.isDisposed()) {
			return;
		}
		checkTechnology(false);
	}
}
