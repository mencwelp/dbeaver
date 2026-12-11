/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jkiss.dbeaver.ext.duckdb.ui.s3;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.dialogs.IMessageProvider;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Client;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Connection;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Credentials;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.utils.GeneralUtils;

import java.util.List;
import java.util.UUID;

final class S3ConnectionDialog extends TitleAreaDialog {
    private static final Log log = Log.getLog(S3ConnectionDialog.class);
    private final S3Connection original;
    private Text name;
    private Text region;
    private Text bucket;
    private Combo authentication;
    private Combo profile;
    private Text ssoStartUrl;
    private Text ssoRegion;
    private Text ssoAccount;
    private Text ssoRole;
    private Text accessKey;
    private Text secretKey;
    private Text sessionToken;
    private S3Connection saved;

    S3ConnectionDialog(@NotNull Shell shell, @Nullable S3Connection original) {
        super(shell);
        this.original = original;
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        setTitle(S3Messages.title);
        setMessage(S3Messages.description);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));
        name = field(form, S3Messages.name, original == null ? "S3" : original.name(), false);
        region = field(form, S3Messages.region, original == null ? "eu-west-1" : original.region(), false);
        bucket = field(form, S3Messages.bucket, original == null ? "" : original.bucket(), false);
        bucket.setToolTipText(S3Messages.bucket_hint);
        new Label(form, SWT.NONE).setText(S3Messages.authentication);
        authentication = new Combo(form, SWT.DROP_DOWN | SWT.READ_ONLY);
        authentication.setItems(S3Messages.profile_auth, S3Messages.key_auth, S3Messages.sso_auth);
        authentication.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        authentication.select(original == null ? 0 : original.sso() != null ? 2 : original.useProfile() ? 0 : 1);
        new Label(form, SWT.NONE).setText(S3Messages.profile);
        profile = new Combo(form, SWT.DROP_DOWN);
        GridData profileLayout = new GridData(SWT.FILL, SWT.CENTER, true, false);
        profileLayout.widthHint = 360;
        profile.setLayoutData(profileLayout);
        profile.setText(original == null ? "default" : original.profile());
        S3Connection.Sso sso = original == null ? null : original.sso();
        ssoStartUrl = field(form, S3Messages.sso_start_url, sso == null ? "" : sso.startUrl(), false);
        ssoStartUrl.setToolTipText(S3Messages.sso_start_hint);
        ssoRegion = field(form, S3Messages.sso_region, sso == null ? "eu-west-1" : sso.region(), false);
        ssoAccount = field(form, S3Messages.sso_account, sso == null ? "" : sso.accountId(), false);
        ssoRole = field(form, S3Messages.sso_role, sso == null ? "" : sso.role(), false);
        accessKey = field(form, S3Messages.access_key, "", false);
        secretKey = field(form, S3Messages.secret_key, "", true);
        sessionToken = field(form, S3Messages.session_token, "", true);
        if (original != null && !original.useProfile()) {
            try {
                S3Credentials credentials = S3Store.credentials(original);
                if (credentials != null) {
                    accessKey.setText(credentials.accessKey());
                    secretKey.setText(credentials.secretKey());
                    sessionToken.setText(credentials.sessionToken());
                }
            } catch (DBException e) {
                setErrorMessage(e.getMessage());
            }
        }
        authentication.addListener(SWT.Selection, event -> updateFields());
        updateFields();
        loadProfiles();
        return area;
    }

    private void loadProfiles() {
        AbstractJob job = new AbstractJob(S3Messages.profile_loading) {
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                try {
                    List<String> profiles = S3Client.listProfiles(monitor);
                    UIUtils.asyncExec(() -> {
                        if (!profile.isDisposed()) {
                            String current = profile.getText();
                            profile.setItems(profiles.toArray(String[]::new));
                            profile.setText(current);
                        }
                    });
                    return Status.OK_STATUS;
                } catch (OperationCanceledException e) {
                    return Status.CANCEL_STATUS;
                } catch (DBException e) {
                    log.warn("Cannot load AWS profile names", e);
                    UIUtils.asyncExec(() -> {
                        if (!profile.isDisposed()) {
                            setMessage(S3Messages.profile_load_failed, IMessageProvider.WARNING);
                        }
                    });
                    return GeneralUtils.makeExceptionStatus(e);
                }
            }
        };
        job.setSystem(true);
        job.schedule();
    }

    private void updateFields() {
        boolean useProfile = authentication.getSelectionIndex() == 0;
        boolean useSso = authentication.getSelectionIndex() == 2;
        profile.setEnabled(useProfile);
        ssoStartUrl.setEnabled(useSso);
        ssoRegion.setEnabled(useSso);
        ssoAccount.setEnabled(useSso);
        ssoRole.setEnabled(useSso);
        accessKey.setEnabled(!useProfile && !useSso);
        secretKey.setEnabled(!useProfile && !useSso);
        sessionToken.setEnabled(!useProfile && !useSso);
    }

    @Override
    protected void okPressed() {
        try {
            boolean useSso = authentication.getSelectionIndex() == 2;
            boolean useProfile = authentication.getSelectionIndex() != 1;
            S3Connection.Sso sso = useSso ? new S3Connection.Sso(
                ssoStartUrl.getText().trim(), ssoRegion.getText().trim(),
                ssoAccount.getText().trim(), ssoRole.getText().trim()) : null;
            S3Connection connection = new S3Connection(
                original == null ? UUID.randomUUID().toString() : original.id(),
                name.getText().trim(), region.getText().trim(), useSso ? "managed-sso" : profile.getText().trim(),
                bucket.getText().trim(), useProfile, sso
            );
            S3Credentials credentials = useProfile ? null
                : new S3Credentials(accessKey.getText().trim(), secretKey.getText(), sessionToken.getText());
            S3Store.save(connection, credentials);
            saved = connection;
            super.okPressed();
        } catch (DBException e) {
            log.warn("Cannot save S3 connection", e);
            setErrorMessage(e.getMessage());
        } catch (IllegalArgumentException e) {
            setErrorMessage(e.getMessage());
        }
    }

    @Nullable
    S3Connection savedConnection() {
        return saved;
    }

    @NotNull
    private static Text field(@NotNull Composite parent, @NotNull String label, @NotNull String value, boolean password) {
        new Label(parent, SWT.NONE).setText(label);
        Text text = new Text(parent, SWT.BORDER | (password ? SWT.PASSWORD : SWT.NONE));
        GridData layout = new GridData(SWT.FILL, SWT.CENTER, true, false);
        layout.widthHint = 360;
        text.setLayoutData(layout);
        text.setText(value);
        return text;
    }

}
