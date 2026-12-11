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

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.jkiss.api.CompositeObjectId;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Client;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Downloads;
import org.jkiss.dbeaver.ext.duckdb.s3.S3DocumentPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3LocalPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3MarkdownPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Preview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3TextPreview;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.editors.json.JSONTextEditor;
import org.jkiss.dbeaver.ui.editors.xml.XMLEditor;
import org.jkiss.dbeaver.ui.swt.ImageConverter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class S3FileActions {
    private S3FileActions() {
    }

    static void download(@NotNull S3Node node, @NotNull IWorkbenchWindow window) {
        if (node.kind == S3Node.Kind.FILE) {
            FileDialog dialog = new FileDialog(window.getShell(), SWT.SAVE);
            dialog.setText(S3Messages.download_file);
            String suggested = node.key.substring(node.key.lastIndexOf('/') + 1);
            dialog.setFileName(suggested.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_"));
            dialog.setOverwrite(false);
            String selected = dialog.open();
            if (selected == null) {
                return;
            }
            Path file = Path.of(selected);
            boolean replace = Files.exists(file);
            if (replace && !MessageDialog.openConfirm(window.getShell(), S3Messages.title, S3Messages.download_replace)) {
                return;
            }
            S3BrowserMenu.job(S3Messages.download_file, monitor -> {
                node.client().downloadTo(monitor, node.bucket, node.key, file, replace);
                downloaded(file);
            });
        } else {
            DirectoryDialog dialog = new DirectoryDialog(window.getShell());
            dialog.setText(S3Messages.download_folder);
            dialog.setMessage(S3Messages.download_directory);
            String selected = dialog.open();
            if (selected != null) {
                S3BrowserMenu.job(S3Messages.download_folder, monitor -> {
                    Path folder = S3Downloads.folder(monitor, node.client(), node.bucket, node.key,
                        Path.of(selected), node.getNodeDisplayName());
                    downloaded(folder);
                });
            }
        }
    }

    private static void downloaded(@NotNull Path file) {
        UIUtils.asyncExec(() -> MessageDialog.openInformation(UIUtils.getActiveWorkbenchShell(), S3Messages.title,
            NLS.bind(S3Messages.download_done, file)));
    }

    static void openFolder(@NotNull S3Node node, @NotNull IWorkbenchWindow window) throws DBException {
        Object selected = choose(window, S3Preview.Format.values(), S3Messages.choose_format);
        if (selected instanceof S3Preview.Format format) {
            S3PreviewEditor.open(node, format);
        }
    }

    static void openContainer(@NotNull S3Node node, @NotNull IWorkbenchWindow window) {
        S3BrowserMenu.job(S3Messages.loading, monitor -> {
            S3Node[] children = node.getChildren(monitor);
            UIUtils.asyncExec(() -> {
                if (!window.getShell().isDisposed()) {
                    Object selected = choose(window, children, S3Messages.choose_table);
                    if (selected instanceof S3Node table) {
                        try {
                            S3PreviewEditor.open(table);
                        } catch (DBException e) {
                            DBWorkbench.getPlatformUI().showError(S3Messages.title, e.getMessage(), e);
                        }
                    }
                }
            });
        });
    }

    @Nullable
    private static Object choose(@NotNull IWorkbenchWindow window, @NotNull Object[] elements, @NotNull String message) {
        ElementListSelectionDialog dialog = new ElementListSelectionDialog(window.getShell(), new LabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof S3Node node ? node.getNodeDisplayName() : element.toString();
            }
        });
        dialog.setTitle(S3Messages.title);
        dialog.setMessage(message);
        dialog.setElements(elements);
        dialog.setMultipleSelection(false);
        return dialog.open() == Window.OK ? dialog.getFirstResult() : null;
    }

    @NotNull
    static List<S3LocalPreview.Table> tables(@NotNull DBRProgressMonitor monitor, @NotNull S3Node node) throws DBException {
        S3LocalPreview.Kind kind = Objects.requireNonNull(S3LocalPreview.Kind.detect(node.key));
        try (S3Client.Download download = node.client().download(monitor, node.bucket, node.key, S3Client.MAX_DOWNLOAD_BYTES)) {
            return S3LocalPreview.tables(monitor, kind == S3LocalPreview.Kind.EXCEL ? null : driver(monitor, kind),
                download.file(), kind);
        }
    }

    @NotNull
    static Driver driver(@NotNull DBRProgressMonitor monitor, @Nullable S3LocalPreview.Kind kind) throws DBException {
        String provider = kind == S3LocalPreview.Kind.SQLITE ? "sqlite" : "duckdb";
        var descriptor = DBWorkbench.getPlatform().getDataSourceProviderRegistry()
            .findDriver(new CompositeObjectId(provider, provider + "_jdbc"));
        if (descriptor == null) {
            throw new DBException("The " + provider + " JDBC driver is unavailable");
        }
        return descriptor.getDefaultDriverLoader().getDriverInstance(monitor);
    }

    static void information(@NotNull S3Node node, @NotNull IWorkbenchWindow window) {
        S3BrowserMenu.job(S3Messages.properties, monitor -> {
            S3Client.ObjectInfo info = node.client().objectInfo(monitor, node.bucket, node.key);
            UIUtils.asyncExec(() -> {
                if (!window.getShell().isDisposed()) {
                    MessageDialog.openInformation(window.getShell(), S3Messages.properties,
                        NLS.bind(S3Messages.object_info, new Object[]{node.getNodeDescription(), info.size(), info.contentType()}));
                }
            });
        });
    }

    static void openText(@NotNull S3Node node, @NotNull IWorkbenchWindow window) {
        S3BrowserMenu.job(S3Messages.loading, monitor -> {
            try (S3Client.Download download = node.client().download(monitor, node.bucket, node.key, S3Client.MAX_TEXT_BYTES)) {
                S3TextPreview.Content content = S3TextPreview.decode(Files.readAllBytes(download.file()), node.key);
                S3TextEditor.Input input = content.kind() == S3TextPreview.Kind.MARKDOWN
                    ? new S3MarkdownEditor.Input(node.getNodeDescription(), content, S3MarkdownPreview.render(monitor, content.text()))
                    : new S3TextEditor.Input(node.getNodeDescription(), content);
                UIUtils.asyncExec(() -> {
                    if (window.getShell().isDisposed()) {
                        return;
                    }
                    if (content.binary()) {
                        MessageDialog.openInformation(window.getShell(), S3Messages.title, S3Messages.binary + "\n\n"
                            + NLS.bind(S3Messages.object_info, new Object[]{
                                node.getNodeDescription(), download.info().size(), download.info().contentType()}));
                        return;
                    }
                    if (content.invalidSyntax()) {
                        MessageDialog.openWarning(window.getShell(), S3Messages.title, S3Messages.invalid_syntax);
                    }
                    String editorId = switch (content.kind()) {
                        case JSON, JSONL -> JSONTextEditor.class.getName();
                        case XML -> XMLEditor.class.getName();
                        case MARKDOWN -> S3MarkdownEditor.ID;
                        default -> S3TextEditor.ID;
                    };
                    try {
                        window.getActivePage().openEditor(input, editorId);
                    } catch (PartInitException e) {
                        DBWorkbench.getPlatformUI().showError(S3Messages.title, S3Messages.failed, e);
                    }
                });
            } catch (IOException e) {
                throw new DBException("Cannot read the temporary S3 text file", e);
            }
        });
    }

    static void openDocument(@NotNull S3Node node, @NotNull IWorkbenchWindow window) {
        S3DocumentPreview.Kind kind = Objects.requireNonNull(S3DocumentPreview.Kind.detect(node.key));
        S3BrowserMenu.job(S3Messages.loading, monitor -> {
            try (S3Client.Download download = node.client().download(monitor, node.bucket, node.key, S3DocumentPreview.MAX_BYTES)) {
                org.eclipse.ui.IEditorInput input;
                String editorId;
                if (kind == S3DocumentPreview.Kind.DOCX) {
                    S3DocumentPreview.Document document = S3DocumentPreview.docx(download.file());
                    var content = new S3TextPreview.Content(document.text(), S3TextPreview.Kind.TEXT, false, false);
                    input = new S3MarkdownEditor.Input(node.getNodeDescription(), content,
                        new S3MarkdownPreview.Rendered(document.html(), Map.of()), true);
                    editorId = S3MarkdownEditor.ID;
                } else {
                    byte[] bytes = Files.readAllBytes(download.file());
                    S3DocumentPreview.Page page = S3DocumentPreview.page(bytes, kind, 0);
                    input = new S3DocumentEditor.Input(node.getNodeDescription(), kind, bytes,
                        ImageConverter.convertToImageData(page.image()), page.count());
                    editorId = S3DocumentEditor.ID;
                }
                UIUtils.asyncExec(() -> {
                    if (!window.getShell().isDisposed()) {
                        try {
                            window.getActivePage().openEditor(input, editorId);
                        } catch (PartInitException e) {
                            DBWorkbench.getPlatformUI().showError(S3Messages.title, S3Messages.failed, e);
                        }
                    }
                });
            } catch (IOException e) {
                throw new DBException("Cannot read the temporary S3 document", e);
            }
        });
    }
}
