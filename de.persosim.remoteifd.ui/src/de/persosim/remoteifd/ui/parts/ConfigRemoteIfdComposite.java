package de.persosim.remoteifd.ui.parts;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.custom.TableEditor;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageDataProvider;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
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

	/** The label for deleting an entry, in the context menu and on the trash can column alike. */
	private static final String DELETE_CERTIFICATE_TEXT = "Delete certificate";

	/** Index of the narrow column at the right edge that carries a trash can per entry. */
	private static final int DELETE_COLUMN = 2;

	/** The space left and right of the trash can within its column, in pixels. */
	private static final int DELETE_COLUMN_PADDING = 6;

	/** The space between the trash can and the edges of its image, in pixels. */
	private static final int TRASH_CAN_INSET = 3;

	/**
	 * Width and height of the trash can image on the delete buttons, in pixels. 24 is the icon's own grid: at
	 * 16 px its stroke of one unit is only 0.67 px wide and reads too light, at 24 px it is drawn 1:1.
	 */
	private static final int TRASH_CAN_SIZE = 24;

	/**
	 * Location of the trash can icon: the application's icon folder, which has it as {@code trash.svg} plus
	 * the PNGs rendered from it, one per edge length ({@code trash24.png}, {@code trash36.png},
	 * {@code trash48.png}, ...), following the naming scheme of the {@code persosim<n>.png} icons there. Read
	 * by name and not through a dependency, like the stylesheets: the RCP depends on this bundle, not the
	 * other way round.
	 */
	private static final String TRASH_CAN_ICON = "platform:/plugin/de.persosim.rcp/icons/trash%d.png";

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

	/** The delete button of every row, placed into the cells of {@link #DELETE_COLUMN} by their editors. */
	private final List<TableEditor> deleteButtons = new ArrayList<>();

	/** The trash can shown on the delete buttons, made on first use and disposed with the table. */
	private Image trashCanImage;

	/** The natural size of a delete button on this platform. It decides the row height and the column width. */
	private Point deleteButtonSize;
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


	@SuppressWarnings("java:S1166") // the host name is only displayed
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
		// A narrow column without a caption at the right edge: one trash can button per entry, which
		// deletes that entry, like "Delete certificate" in the context menu but discoverable without
		// it. The buttons are placed into the cells by refreshTable.
		TableColumn colDelete = new TableColumn(certificatesTable, SWT.CENTER);
		colDelete.setResizable(false);
		colDelete.setToolTipText(DELETE_CERTIFICATE_TEXT);
		// A row is as high as its button needs. The buttons are laid over the cells, and a cell lower than a
		// button squeezes it. On GTK a push button is noticeably taller than a line of text, so the row height
		// is taken from the button. Computed once, before there is a row.
		deleteButtonSize = measureDeleteButton();
		certificatesTable.addListener(SWT.MeasureItem, event -> event.height = Math.max(event.height,
				deleteButtonSize.y));
		// The buttons and their image belong to this panel, not to the table rows: a TableEditor's control is
		// not disposed with its row.
		certificatesTable.addDisposeListener(e -> {
			disposeDeleteButtons();
			if (trashCanImage != null && !trashCanImage.isDisposed()) {
				trashCanImage.dispose();
			}
		});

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
		delete.setText(DELETE_CERTIFICATE_TEXT);

		// The menu belongs to a row, not to the table: it is only offered where the pointer is over
		// an entry (below the last one there is nothing to delete), and it deletes that entry, not
		// the current selection.
		certificatesTable.addListener(SWT.MenuDetect, event -> {
			certificateUnderCursor = rowAt(certificatesTable.toControl(event.x, event.y));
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
				certificateUnderCursor = null;
				deleteCertificate(selectedItem.getData());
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

		// The buttons sit on top of the rows, not in them, so they have to move with the rows.
		disposeDeleteButtons();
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
			addDeleteButton(item);
		}

		layoutColumns();
	}

	/**
	 * Puts a trash can button into the last cell of a row. Pressing it deletes that row's entry. The
	 * entry is taken from the row when the button is created, so it is the one next to the button.
	 *
	 * @param item the row
	 */
	private void addDeleteButton(TableItem item) {
		Button delete = new Button(certificatesTable, SWT.PUSH);
		delete.setImage(trashCanImage());
		delete.setToolTipText(DELETE_CERTIFICATE_TEXT);
		Object entry = item.getData();
		delete.addListener(SWT.Selection, e -> {
			// Deferred: the table is emptied and refilled, which disposes this button while it is
			// still dispatching its event.
			delete.getDisplay().asyncExec(() -> deleteCertificate(entry));
		});

		TableEditor editor = new TableEditor(certificatesTable);
		editor.grabHorizontal = true;
		editor.grabVertical = true;
		// The row is as high as the button (see the MeasureItem listener), but GTK reports a cell only as
		// high as its text, and a button fitted to that is squeezed. So the button keeps its own height and
		// starts at the top of the cell, which is the top of the row. Where the cell is the whole row
		// (Windows) it fills it.
		editor.minimumHeight = deleteButtonSize.y;
		editor.verticalAlignment = SWT.TOP;
		editor.setEditor(delete, item, DELETE_COLUMN);
		deleteButtons.add(editor);
	}

	/** Removes the delete buttons of all rows, together with the editors that placed them. */
	private void disposeDeleteButtons() {
		for (TableEditor editor : deleteButtons) {
			Control button = editor.getEditor();
			if (button != null && !button.isDisposed()) {
				button.dispose();
			}
			editor.dispose();
		}
		deleteButtons.clear();
	}

	/**
	 * @return the trash can for the delete buttons: the application's icon, or a drawn one where that cannot be
	 *         read. Created on first use and disposed with the table
	 */
	private Image trashCanImage() {
		if (trashCanImage == null || trashCanImage.isDisposed()) {
			Display display = certificatesTable.getDisplay();
			if (trashCanIconData(TRASH_CAN_SIZE) != null) {
				// One image per zoom level, as the About logo does: the platform asks for the size it needs, so
				// the icon stays crisp on a HiDPI display (24 px at 100 %, 36 at 150 %, 48 at 200 %). A size that
				// is not shipped returns null, and SWT then scales the 100 % one.
				trashCanImage = new Image(display, (ImageDataProvider) zoom -> trashCanIconData(
						zoom >= 200 ? 2 * TRASH_CAN_SIZE : zoom >= 150 ? TRASH_CAN_SIZE * 3 / 2 : TRASH_CAN_SIZE));
			} else {
				// Without the application's icons (this panel outside the RCP) the trash can is drawn.
				// Black like the label of every push button: in both colour schemes the button's surface is
				// the same light blue (see the Button rule of either stylesheet).
				trashCanImage = trashCanImage(display, TRASH_CAN_SIZE, new RGB(0, 0, 0));
			}
		}
		return trashCanImage;
	}

	/**
	 * @param size the icon's edge length in pixels
	 * @return the image data of the trash can PNG of that size, or {@code null} where it cannot be read
	 */
	private static ImageData trashCanIconData(int size) {
		String location = String.format(TRASH_CAN_ICON, size);
		try (InputStream in = URI.create(location).toURL().openStream()) {
			return new ImageData(in);
		} catch (IOException | IllegalArgumentException | SWTException e) {
			BasicLogger.logException("Trash can icon " + location + " not available", e, LogLevel.DEBUG);
			return null;
		}
	}

	/**
	 * Makes a trash can image with a transparent background: drawn black on white, the darkness of each pixel
	 * then becomes its opacity, so the anti-aliased edges blend into whatever surface the button has.
	 *
	 * @param display where the image is made
	 * @param size    width and height in pixels
	 * @param colour  the colour of the trash can
	 * @return the image, which the caller disposes
	 */
	static Image trashCanImage(Display display, int size, RGB colour) {
		Image drawn = new Image(display, size, size);
		ImageData pixels;
		GC gc = new GC(drawn);
		try {
			gc.setBackground(display.getSystemColor(SWT.COLOR_WHITE));
			gc.fillRectangle(0, 0, size, size);
			gc.setForeground(display.getSystemColor(SWT.COLOR_BLACK));
			drawTrashCan(gc, new Rectangle(-TRASH_CAN_INSET, -TRASH_CAN_INSET, size + 2 * TRASH_CAN_INSET,
					size + 2 * TRASH_CAN_INSET));
		} finally {
			gc.dispose();
			pixels = drawn.getImageData();
			drawn.dispose();
		}
		ImageData result = new ImageData(size, size, 24, new PaletteData(0xFF0000, 0x00FF00, 0x0000FF));
		int colourPixel = result.palette.getPixel(colour);
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				RGB rgb = pixels.palette.getRGB(pixels.getPixel(x, y));
				result.setPixel(x, y, colourPixel);
				result.setAlpha(x, y, 255 - (rgb.red + rgb.green + rgb.blue) / 3);
			}
		}
		return new Image(display, result);
	}

	/**
	 * Splits the table between its columns: the trash can column at the right edge gets what it needs, the rest
	 * goes a quarter to the name and three quarters to the certificate.
	 * <p>
	 * Called after every refresh and on every resize, because the table has no width at all while it is being
	 * built.
	 */
	private void layoutColumns() {
		if (certificatesTable == null || certificatesTable.isDisposed()
				|| certificatesTable.getColumnCount() <= DELETE_COLUMN || layoutingColumns) {
			// Re-entrant: setting a width can make the horizontal scroll bar appear or disappear, which
			// changes the client area and causes another resize. Without this guard the two feed each
			// other and the window never comes to rest.
			return;
		}
		layoutingColumns = true;
		try {
			TableColumn name = certificatesTable.getColumn(0);
			TableColumn certificate = certificatesTable.getColumn(1);
			TableColumn delete = certificatesTable.getColumn(DELETE_COLUMN);
			// No pack(): the widths are a fixed share of the table, not of the content. Packing would set a
			// column to its content width, the columns together would exceed the table, the horizontal scroll
			// bar would appear, and the resulting resize would start the whole thing again.
			int available = certificatesTable.getClientArea().width;
			int[] widths = columnWidths(available, deleteColumnWidth());
			name.setWidth(widths[0]);
			certificate.setWidth(widths[1]);
			delete.setWidth(widths[2]);
			lastColumnLayoutWidth = available;
		} finally {
			layoutingColumns = false;
		}
	}

	/**
	 * The rule behind {@link #layoutColumns()} - without widgets, so it can be checked on its own.
	 *
	 * @param available   the table's client width; 0 while the table has no size yet
	 * @param deleteWidth the width of the trash can column, which it always gets
	 * @return the three widths: of what the trash can column leaves, a quarter for the name column and the
	 *         remaining three quarters for the certificate column, then the trash can column. Together they are
	 *         exactly {@code available} where it holds the trash can column, so this distribution cannot make a
	 *         scroll bar appear
	 */
	static int[] columnWidths(int available, int deleteWidth) {
		int rest = available - deleteWidth;
		if (rest <= 0) {
			// No size yet. The resize that follows does the real work.
			return new int[] { MIN_NAME_COLUMN_WIDTH, MIN_CERTIFICATE_COLUMN_WIDTH, deleteWidth };
		}
		int nameWidth = rest / 4;
		// The rest, not another quarter calculation: the columns together are then exactly the table's width,
		// so this distribution can never make the horizontal scroll bar appear.
		return new int[] { nameWidth, rest - nameWidth, deleteWidth };
	}

	/** @return how wide the delete column is: what a delete button needs, plus a little air on either side */
	private int deleteColumnWidth() {
		int buttonWidth = deleteButtonSize != null ? deleteButtonSize.x : TRASH_CAN_SIZE;
		return buttonWidth + 2 * DELETE_COLUMN_PADDING;
	}

	/**
	 * @return the size a delete button takes on this platform, taken from a temporary button that is
	 *         disposed again
	 */
	private Point measureDeleteButton() {
		Button probe = new Button(certificatesTable, SWT.PUSH);
		try {
			probe.setImage(trashCanImage());
			return probe.computeSize(SWT.DEFAULT, SWT.DEFAULT);
		} finally {
			probe.dispose();
		}
	}

	/**
	 * The row at a point in the table, whichever column the point is in. {@link Table#getItem(Point)} alone is
	 * not enough: without {@link SWT#FULL_SELECTION} it is documented to answer only where a row can be
	 * selected, which on Windows is the first column, so over the certificate column it returns {@code null}
	 * there and the context menu would be refused. (GTK answers in every column, so this costs it nothing.)
	 *
	 * @param point the point, in the table's coordinates
	 * @return the row, or {@code null} where there is none (below the last one, outside the table)
	 */
	private TableItem rowAt(Point point) {
		TableItem item = certificatesTable.getItem(point);
		if (item != null) {
			return item;
		}
		if (point.x < 0 || point.x >= certificatesTable.getClientArea().width) {
			return null;
		}
		for (int i = certificatesTable.getTopIndex(); i < certificatesTable.getItemCount(); i++) {
			TableItem row = certificatesTable.getItem(i);
			Rectangle bounds = row.getBounds(0);
			if (point.y < bounds.y) {
				break;
			}
			if (point.y < bounds.y + bounds.height) {
				return row;
			}
		}
		return null;
	}

	/**
	 * Deletes a paired device. Used by "Delete certificate" in the context menu and by the button of its row.
	 *
	 * @param entry the data of the entry's row, i.e. the certificate with its name. Anything else is ignored
	 */
	private void deleteCertificate(Object entry) {
		if (certificatesTable == null || certificatesTable.isDisposed()) {
			return;
		}
		if (entry instanceof Map.Entry<?, ?> paired && paired.getKey() instanceof Certificate cert) {
			Activator.getRemoteIfdConfig().deletePairedCertificate(cert);
			refreshTable(certificatesTable);
			// Deleting the last paired device makes the technology unusable: the reverse of the same state
			// change.
			recheckAfterStateChange();
		}
	}

	/**
	 * Draws a trash can into a cell: lid with handle, and a body narrowing to the bottom with two grooves. In
	 * the colour the graphics context carries.
	 *
	 * @param gc   the graphics context of the paint event
	 * @param cell the bounds of the cell
	 */
	static void drawTrashCan(GC gc, Rectangle cell) {
		int size = Math.min(cell.width, cell.height) - 2 * TRASH_CAN_INSET;
		if (size < 6) {
			return;
		}
		int x = cell.x + (cell.width - size) / 2;
		int y = cell.y + (cell.height - size) / 2;
		int lidY = y + size / 5;
		int lineWidth = Math.max(1, Math.round(size / 10f));

		int oldAntialias = gc.getAntialias();
		int oldLineWidth = gc.getLineWidth();
		int oldLineCap = gc.getLineCap();
		gc.setAntialias(SWT.ON);
		gc.setLineWidth(lineWidth);
		gc.setLineCap(SWT.CAP_ROUND);

		// The handle on top of the lid, and the lid across the whole width.
		int handleLeft = x + size * 3 / 8;
		int handleRight = x + size * 5 / 8;
		gc.drawPolyline(new int[] { handleLeft, lidY, handleLeft, y, handleRight, y, handleRight, lidY });
		gc.drawLine(x, lidY, x + size, lidY);

		// The body, a little narrower at the bottom than at the top.
		int bodyTop = lidY + lineWidth + 1;
		int bottom = y + size;
		gc.drawPolygon(new int[] { x + size / 8, bodyTop, x + size * 7 / 8, bodyTop, x + size * 3 / 4, bottom,
				x + size / 4, bottom });

		// Two grooves in the body.
		int grooveTop = bodyTop + size / 6;
		int grooveBottom = bottom - size / 6;
		if (grooveBottom > grooveTop) {
			gc.drawLine(x + size * 5 / 12, grooveTop, x + size * 5 / 12, grooveBottom);
			gc.drawLine(x + size * 7 / 12, grooveTop, x + size * 7 / 12, grooveBottom);
		}

		gc.setLineCap(oldLineCap);
		gc.setLineWidth(oldLineWidth);
		gc.setAntialias(oldAntialias);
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
