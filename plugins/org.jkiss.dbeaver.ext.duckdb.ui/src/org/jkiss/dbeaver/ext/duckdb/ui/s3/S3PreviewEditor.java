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

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.PlatformObject;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.*;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.*;
import org.eclipse.ui.part.EditorPart;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Client;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Connection;
import org.jkiss.dbeaver.ext.duckdb.s3.S3LocalPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Preview;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.utils.GeneralUtils;

import java.sql.Driver;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public class S3PreviewEditor extends EditorPart {
    public static final String ID = "org.jkiss.dbeaver.ext.duckdb.ui.s3.preview";
    private static boolean nativeExtensionApproved;
    private Input input;
    private TableViewer viewer;
    private Spinner rowLimit;
    private Text filter;
    private Label status;
    private Button refresh;
    private Button cancel;
    private AbstractJob loadJob;
    private int sortColumn = -1;
    private boolean descending;

    static void open(@NotNull S3Node node, @NotNull S3Preview.Format format) throws DBException {
        open(new Input(node, format));
    }

    static void open(@NotNull S3Node node) throws DBException {
        open(new Input(node, null));
    }

    private static void open(@NotNull Input input) throws DBException {
        if ((input.localKind == null || input.localKind == S3LocalPreview.Kind.EXCEL) && !nativeExtensionApproved) {
            if (!MessageDialog.openQuestion(UIUtils.getActiveWorkbenchShell(), S3Messages.title, S3Messages.native_approval)) {
                return;
            }
            nativeExtensionApproved = true;
        }
        try {
            UIUtils.getActiveWorkbenchWindow().getActivePage().openEditor(input, ID);
        } catch (PartInitException e) {
            throw new DBException("Cannot open S3 preview editor", e);
        }
    }

    @Override
    public void init(IEditorSite site, IEditorInput editorInput) throws PartInitException {
        if (!(editorInput instanceof Input s3Input)) {
            throw new PartInitException("S3 preview input is required");
        }
        input = s3Input;
        setSite(site);
        setInput(editorInput);
        setPartName(input.getName() + " [" + S3Messages.readonly + "]");
        setTitleToolTip(input.getToolTipText());
    }

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(1, false));
        Composite toolbar = new Composite(parent, SWT.NONE);
        toolbar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        toolbar.setLayout(new GridLayout(7, false));
        new Label(toolbar, SWT.NONE).setText(S3Messages.row_limit);
        rowLimit = new Spinner(toolbar, SWT.BORDER);
        rowLimit.setMinimum(1);
        rowLimit.setMaximum(S3Preview.MAX_ROWS);
        rowLimit.setSelection(1000);
        rowLimit.setToolTipText(S3Messages.limit_hint);
        refresh = new Button(toolbar, SWT.PUSH);
        refresh.setText(S3Messages.refresh);
        refresh.addListener(SWT.Selection, event -> load());
        cancel = new Button(toolbar, SWT.PUSH);
        cancel.setText(S3Messages.cancel);
        cancel.setEnabled(false);
        cancel.addListener(SWT.Selection, event -> {
            if (loadJob != null) {
                loadJob.cancel();
            }
        });
        new Label(toolbar, SWT.NONE).setText(S3Messages.filter);
        filter = new Text(toolbar, SWT.BORDER | SWT.SEARCH);
        filter.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        filter.addModifyListener(event -> viewer.refresh());
        viewer = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.MULTI | SWT.VIRTUAL);
        viewer.getTable().setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        viewer.getTable().setHeaderVisible(true);
        viewer.getTable().setLinesVisible(true);
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        viewer.addFilter(new ViewerFilter() {
            @Override
            public boolean select(Viewer source, Object parentElement, Object element) {
                String needle = filter.getText().toLowerCase(Locale.ROOT);
                return needle.isEmpty() || Arrays.stream((String[]) element)
                    .anyMatch(value -> value != null && value.toLowerCase(Locale.ROOT).contains(needle));
            }
        });
        getSite().setSelectionProvider(viewer);
        status = new Label(parent, SWT.WRAP);
        status.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Label hint = new Label(parent, SWT.WRAP);
        hint.setText(S3Messages.local_filter);
        hint.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        load();
    }

    private void load() {
        int limit = rowLimit.getSelection();
        refresh.setEnabled(false);
        rowLimit.setEnabled(false);
        cancel.setEnabled(true);
        status.setText(S3Messages.loading);
        viewer.setInput(List.of());
        loadJob = new AbstractJob(S3Messages.loading) {
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                try {
                    S3Client client = new S3Client(input.connection, S3Store.credentials(input.connection));
                    Driver jdbc = S3FileActions.driver(monitor, input.localKind);
                    S3Preview.Data data;
                    if (input.localKind != null) {
                        try (S3Client.Download download = client.download(
                            monitor, input.bucket, input.key, S3Client.MAX_DOWNLOAD_BYTES)
                        ) {
                            data = S3LocalPreview.read(monitor, jdbc, download.file(), input.localKind,
                                Objects.requireNonNull(input.table), limit);
                        }
                    } else {
                        List<String> files = S3Preview.files(monitor, client, input.bucket, input.key, input.directory,
                            Objects.requireNonNull(input.format));
                        data = S3Preview.read(monitor, jdbc, input.connection, client.resolveCredentials(monitor),
                            input.bucket, files, input.format, limit);
                    }
                    UIUtils.asyncExec(() -> {
                        if (!viewer.getTable().isDisposed()) {
                            display(data);
                        }
                    });
                    return Status.OK_STATUS;
                } catch (OperationCanceledException e) {
                    updateStatus(S3Messages.cancelled);
                    return Status.CANCEL_STATUS;
                } catch (DBException e) {
                    UIUtils.asyncExec(() -> {
                        if (!viewer.getTable().isDisposed()) {
                            status.setText(S3Messages.failed);
                            DBWorkbench.getPlatformUI().showError(S3Messages.title, S3Messages.failed, e);
                        }
                    });
                    return GeneralUtils.makeExceptionStatus(e);
                } finally {
                    UIUtils.asyncExec(() -> {
                        if (!viewer.getTable().isDisposed()) {
                            refresh.setEnabled(true);
                            rowLimit.setEnabled(true);
                            cancel.setEnabled(false);
                            loadJob = null;
                        }
                    });
                }
            }
        };
        loadJob.setUser(true);
        loadJob.schedule();
    }

    private void updateStatus(@NotNull String message) {
        UIUtils.asyncExec(() -> {
            if (!viewer.getTable().isDisposed()) {
                status.setText(message);
            }
        });
    }

    private void display(@NotNull S3Preview.Data data) {
        for (TableColumn column : viewer.getTable().getColumns()) {
            column.dispose();
        }
        sortColumn = -1;
        viewer.setComparator(null);
        for (int i = 0; i < data.columns().size(); i++) {
            int index = i;
            TableViewerColumn column = new TableViewerColumn(viewer, SWT.NONE);
            column.getColumn().setText(data.columns().get(i));
            column.getColumn().setWidth(170);
            column.setLabelProvider(new ColumnLabelProvider() {
                @Override
                public String getText(Object element) {
                    String value = ((String[]) element)[index];
                    return value == null ? "[NULL]" : value;
                }
            });
            column.getColumn().addListener(SWT.Selection, event -> {
                descending = sortColumn == index && !descending;
                sortColumn = index;
                viewer.getTable().setSortColumn(column.getColumn());
                viewer.getTable().setSortDirection(descending ? SWT.DOWN : SWT.UP);
                viewer.setComparator(new ViewerComparator() {
                    @Override
                    public int compare(Viewer source, Object left, Object right) {
                        int result = Comparator.nullsFirst(String::compareTo).compare(
                            ((String[]) left)[index], ((String[]) right)[index]);
                        return descending ? -Integer.signum(result) : Integer.signum(result);
                    }
                });
            });
        }
        viewer.setInput(data.rows());
        status.setText(NLS.bind(S3Messages.loaded, data.rows().size()) + (data.hasMore() ? " " + S3Messages.limited : ""));
        status.getParent().layout(true, true);
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        if (loadJob != null) {
            loadJob.cancel();
        }
        super.dispose();
    }

    @Override
    public void doSave(IProgressMonitor monitor) {
    }

    @Override
    public void doSaveAs() {
    }

    @Override
    public boolean isDirty() {
        return false;
    }

    @Override
    public boolean isSaveAsAllowed() {
        return false;
    }

    private static final class Input extends PlatformObject implements IEditorInput {
        private final S3Connection connection;
        private final String bucket;
        private final String key;
        private final boolean directory;
        private final S3Preview.Format format;
        private final S3LocalPreview.Kind localKind;
        private final S3LocalPreview.Table table;

        private Input(@NotNull S3Node node, @Nullable S3Preview.Format format) {
            connection = Objects.requireNonNull(node.connection);
            bucket = node.bucket;
            key = node.key;
            directory = node.kind == S3Node.Kind.FOLDER || node.kind == S3Node.Kind.BUCKET;
            this.format = format;
            localKind = format == null ? S3LocalPreview.Kind.detect(key) : null;
            table = node.table;
        }

        @Override
        public boolean exists() {
            return false;
        }

        @Override
        @NotNull
        public String getName() {
            return (key.isEmpty() ? bucket : key) + " (" + (table == null ? format : table) + ")";
        }

        @Override
        @Nullable
        public ImageDescriptor getImageDescriptor() {
            return null;
        }

        @Override
        @Nullable
        public IPersistableElement getPersistable() {
            return null;
        }

        @Override
        @NotNull
        public String getToolTipText() {
            return "s3://" + bucket + "/" + key;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Input that && connection.equals(that.connection) && bucket.equals(that.bucket)
                && key.equals(that.key) && directory == that.directory && format == that.format && Objects.equals(table, that.table);
        }

        @Override
        public int hashCode() {
            return Objects.hash(connection, bucket, key, directory, format, table);
        }
    }
}
