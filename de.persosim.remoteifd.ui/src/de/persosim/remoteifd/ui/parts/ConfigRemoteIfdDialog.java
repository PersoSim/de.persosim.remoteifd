package de.persosim.remoteifd.ui.parts;

import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.workbench.modeling.EPartService;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;

import de.persosim.driver.connector.ui.parts.ReaderPart;
import de.persosim.simulator.preferences.PreferenceConstants.ReaderType;

public class ConfigRemoteIfdDialog extends Dialog {

	private static final String DIALOG_NAME = "PersoSim - Configure Remote IFD";

	private final MPart readerPart;
	private ConfigRemoteIfdComposite content;
	private EPartService partService;

	public ConfigRemoteIfdDialog(Shell parentShell, EPartService partService, MPart readerPart) {
		super(parentShell);
		this.readerPart = readerPart;
		this.partService = partService;
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite container = (Composite) super.createDialogArea(parent);
		container.setLayout(new GridLayout(1, false));

		if (readerPart != null && readerPart.getObject() instanceof ReaderPart readerPartObject) {
			readerPartObject.switchReaderType(ReaderType.NONE, null, false);
			content = new ConfigRemoteIfdComposite(container, SWT.NONE, partService, readerPartObject);
			content.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		}

		return container;
	}

	@Override
	protected void handleShellCloseEvent() {
		if (content != null) {
			content.disposePairing();
		}
		super.handleShellCloseEvent();
	}

	@Override
	protected void configureShell(Shell newShell) {
		super.configureShell(newShell);
		// Inherit the typeface of the window that opened this dialog (the PersoSim shells set it). Otherwise the
		// dialog would use the system font.
		Shell parent = getParentShell();
		if (parent != null && !parent.isDisposed()) {
			newShell.setFont(parent.getFont());
		}
		newShell.setText(DIALOG_NAME);
	}
}