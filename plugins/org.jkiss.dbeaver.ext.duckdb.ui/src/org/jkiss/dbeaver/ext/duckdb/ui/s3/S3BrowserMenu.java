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
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.osgi.util.NLS;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.actions.CompoundContributionItem;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Client;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Connection;
import org.jkiss.dbeaver.ext.duckdb.s3.S3LocalPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Preview;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.utils.GeneralUtils;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;

public class S3BrowserMenu extends CompoundContributionItem {
    @Override
    @NotNull
    protected IContributionItem[] getContributionItems() {
        var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null || !(window.getSelectionService().getSelection() instanceof IStructuredSelection selection)
            || selection.size() != 1 || !(selection.getFirstElement() instanceof S3Node node)
        ) {
            return new IContributionItem[0];
        }
        List<IContributionItem> actions = new ArrayList<>();
        if (node.kind == S3Node.Kind.ROOT) {
            actions.add(action(S3Messages.add, () -> {
                S3ConnectionDialog dialog = new S3ConnectionDialog(window.getShell(), null);
                if (dialog.open() == Window.OK) {
                    node.refreshNode(new VoidProgressMonitor(), this);
                    S3Connection saved = dialog.savedConnection();
                    if (saved != null && saved.sso() != null) {
                        job(S3Messages.login, monitor -> {
                            new S3Client(saved, null).login(monitor);
                            node.refreshNode(monitor, this);
                            UIUtils.asyncExec(() -> {
                                if (!window.getShell().isDisposed()) {
                                    MessageDialog.openInformation(window.getShell(), S3Messages.title, S3Messages.login_done);
                                }
                            });
                        });
                    }
                }
            }));
        }
        if (node.kind == S3Node.Kind.CONNECTION) {
            actions.add(action(S3Messages.edit, () -> {
                if (new S3ConnectionDialog(window.getShell(), node.connection).open() == Window.OK) {
                    node.getParentNode().refreshNode(new VoidProgressMonitor(), this);
                }
            }));
            actions.add(action(S3Messages.remove, () -> {
                if (MessageDialog.openConfirm(window.getShell(), S3Messages.title, S3Messages.remove_confirm)) {
                    S3Store.delete(node.connection);
                    node.getParentNode().refreshNode(new VoidProgressMonitor(), this);
                }
            }));
            if (node.connection.useProfile()) {
                actions.add(action(S3Messages.login, () -> job(S3Messages.login, monitor -> {
                    node.client().login(monitor);
                    node.refreshNode(monitor, this);
                    UIUtils.asyncExec(() -> MessageDialog.openInformation(window.getShell(), S3Messages.title, S3Messages.login_done));
                })));
            }
        }
        if (node.kind == S3Node.Kind.MORE) {
            actions.add(action(S3Messages.more, node::loadNextPage));
        }
        boolean directory = node.kind == S3Node.Kind.FOLDER || node.kind == S3Node.Kind.BUCKET;
        if (directory) {
            actions.add(action(S3Messages.count_files, () -> {
                if (!MessageDialog.openConfirm(window.getShell(), S3Messages.count_files, S3Messages.count_confirm)) {
                    return;
                }
                String prefix = node.key + node.searchPrefix();
                job(S3Messages.count_files, monitor -> {
                    long count = node.client().countFiles(monitor, node.bucket, prefix);
                    UIUtils.asyncExec(() -> {
                        if (!window.getShell().isDisposed()) {
                            MessageDialog.openInformation(window.getShell(), S3Messages.count_files,
                                NLS.bind(S3Messages.count_result, new Object[]{
                                    node.bucket, prefix, NumberFormat.getIntegerInstance().format(count)}));
                        }
                    });
                });
            }));
            actions.add(action(S3Messages.prefix_search, () -> {
                InputDialog dialog = new InputDialog(window.getShell(), S3Messages.prefix_search,
                    S3Messages.prefix_description, node.searchPrefix(), null);
                if (dialog.open() == Window.OK) {
                    node.setSearchPrefix(dialog.getValue());
                }
            }));
            if (!node.searchPrefix().isEmpty()) {
                actions.add(action(S3Messages.prefix_clear, () -> node.setSearchPrefix("")));
            }
        }
        if (directory || node.kind == S3Node.Kind.FILE) {
            actions.add(action(directory ? S3Messages.download_folder : S3Messages.download_file,
                () -> S3FileActions.download(node, window)));
        }
        if (directory || node.kind == S3Node.Kind.FILE) {
            for (S3Preview.Format format : S3Preview.Format.values()) {
                if (directory || format.accepts(node.key)) {
                    actions.add(action(NLS.bind(S3Messages.preview_format, format),
                        () -> S3PreviewEditor.open(node, format)));
                }
            }
        }
        if (node.kind == S3Node.Kind.FILE) {
            actions.add(action(S3Messages.preview_text, () -> S3FileActions.openText(node, window)));
            actions.add(action(S3Messages.properties, () -> S3FileActions.information(node, window)));
            if (S3LocalPreview.Kind.detect(node.key) != null) {
                actions.add(action(S3Messages.browse_tables, () -> S3FileActions.openContainer(node, window)));
            }
        }
        if (node.kind == S3Node.Kind.TABLE) {
            actions.add(action(S3Messages.preview_table, () -> S3PreviewEditor.open(node)));
        }
        if (node.kind != S3Node.Kind.MORE && node.kind != S3Node.Kind.TABLE) {
            actions.add(action(S3Messages.refresh, () -> node.refreshNode(new VoidProgressMonitor(), this)));
        }
        return actions.toArray(IContributionItem[]::new);
    }

    @NotNull
    private static IContributionItem action(@NotNull String label, @NotNull CheckedAction task) {
        return new ActionContributionItem(new Action(label) {
            @Override
            public void run() {
                try {
                    task.run();
                } catch (DBException e) {
                    DBWorkbench.getPlatformUI().showError(S3Messages.title, e.getMessage(), e);
                }
            }
        });
    }

    static void job(@NotNull String label, @NotNull BackgroundAction task) {
        AbstractJob job = new AbstractJob(label) {
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                try {
                    task.run(monitor);
                    return Status.OK_STATUS;
                } catch (OperationCanceledException e) {
                    return Status.CANCEL_STATUS;
                } catch (DBException e) {
                    UIUtils.asyncExec(() -> DBWorkbench.getPlatformUI().showError(S3Messages.title, e.getMessage(), e));
                    return GeneralUtils.makeExceptionStatus(e);
                }
            }
        };
        job.setUser(true);
        job.schedule();
    }

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws DBException;
    }

    @FunctionalInterface
    interface BackgroundAction {
        void run(DBRProgressMonitor monitor) throws DBException;
    }
}
