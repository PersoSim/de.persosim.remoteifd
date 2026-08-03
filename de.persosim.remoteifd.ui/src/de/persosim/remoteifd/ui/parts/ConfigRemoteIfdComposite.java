package de.persosim.remoteifd.ui.parts;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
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
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;

import de.persosim.driver.connector.ui.checkers.ValidatedConfiguration;
import de.persosim.driver.connector.ui.checkers.ValidatedInput;
import de.persosim.driver.connector.ui.parts.ReaderPart;
import de.persosim.remoteifd.ui.Activator;
import de.persosim.remoteifd.ui.PreferenceConstants;
import de.persosim.simulator.checkers.FieldCheckResult.State;
import de.persosim.simulator.checkers.NotEmptyChecker;
import de.persosim.simulator.preferences.PersoSimPreferenceManager;
import de.persosim.simulator.preferences.PreferenceConstants.ReaderType;
import de.persosim.websocket.HandshakeResultListener;
import de.persosim.websocket.RemoteIfdConfigManager;
import de.persosim.websocket.WebsocketComm;

public class ConfigRemoteIfdComposite extends Composite implements ValidatedConfiguration {

	private static final String START_PAIRING_TEXT = "Start pairing";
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
					MessageBox mb = new MessageBox(getShell(), success ? SWT.ICON_INFORMATION : SWT.ICON_ERROR);
					mb.setMessage(success ? "Pairing successful" : "Pairing failed");
					mb.setText(success ? "Pairing successful" : "Pairing failed");
					mb.open();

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
