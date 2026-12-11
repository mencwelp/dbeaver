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

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.osgi.util.NLS;
import org.eclipse.ui.IWorkbenchWindow;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Client;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Connection;
import org.jkiss.dbeaver.ext.duckdb.s3.S3DocumentPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3LocalPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Preview;
import org.jkiss.dbeaver.model.DBIcon;
import org.jkiss.dbeaver.model.DBPImage;
import org.jkiss.dbeaver.model.navigator.DBNEvent;
import org.jkiss.dbeaver.model.navigator.DBNLazyNode;
import org.jkiss.dbeaver.model.navigator.DBNNode;
import org.jkiss.dbeaver.model.navigator.DBNObjectNode;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.navigator.INavigatorObjectManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class S3Node extends DBNNode implements DBNLazyNode, DBNObjectNode, INavigatorObjectManager {
    enum Kind { ROOT, CONNECTION, BUCKET, FOLDER, FILE, TABLE, MORE }

    final Kind kind;
    final S3Connection connection;
    final String bucket;
    final String key;
    final S3LocalPreview.Table table;
    private final String label;
    private volatile List<S3Node> children;
    private volatile String continuationToken = "";
    private volatile String searchPrefix = "";
    private volatile boolean disposed;
    private int generation;

    S3Node(
        @NotNull DBNNode parent,
        @NotNull Kind kind,
        @Nullable S3Connection connection,
        @NotNull String bucket,
        @NotNull String key,
        @NotNull String label
    ) {
        this(parent, kind, connection, bucket, key, label, null);
    }

    private S3Node(
        @NotNull DBNNode parent, @NotNull Kind kind, @Nullable S3Connection connection,
        @NotNull String bucket, @NotNull String key, @NotNull String label, @Nullable S3LocalPreview.Table table
    ) {
        super(parent);
        this.kind = kind;
        this.connection = connection;
        this.bucket = bucket;
        this.key = key;
        this.label = label;
        this.table = table;
    }

    @Override
    @NotNull
    public String getNodeDisplayName() {
        String prefix = searchPrefix;
        return prefix.isEmpty() ? label : NLS.bind(S3Messages.prefix_label, label, prefix);
    }

    @Override
    @NotNull
    public String getNodeType() {
        return "s3-" + kind.name();
    }

    @Override
    @NotNull
    public String getNodeId() {
        return kind == Kind.CONNECTION ? Objects.requireNonNull(connection).id()
            : kind + ":" + bucket + ":" + key + (table == null ? "" : ":" + table.schema() + ":" + table.name());
    }

    @Override
    @NotNull
    public String getNodeDescription() {
        return bucket.isEmpty() ? S3Messages.description : "s3://" + bucket + "/" + key;
    }

    @Override
    @NotNull
    public DBPImage getNodeIcon() {
        return switch (kind) {
            case ROOT, CONNECTION, BUCKET -> DBIcon.TREE_DATABASE;
            case FOLDER -> DBIcon.TREE_FOLDER;
            case TABLE -> DBIcon.TREE_TABLE;
            default -> DBIcon.TREE_FILE;
        };
    }

    @Override
    protected boolean allowsChildren() {
        return kind == Kind.FILE ? S3LocalPreview.Kind.detect(key) != null : kind != Kind.TABLE && kind != Kind.MORE;
    }

    @Override
    public boolean allowsOpen() {
        return kind == Kind.FILE || kind == Kind.TABLE || kind == Kind.FOLDER || kind == Kind.BUCKET || kind == Kind.MORE;
    }

    @Override
    @NotNull
    public Object getNodeObject() {
        return this;
    }

    @Override
    public int getSupportedFeatures() {
        return allowsOpen() ? FEATURE_OPEN : 0;
    }

    @Override
    public void openObjectEditor(@NotNull IWorkbenchWindow window, @NotNull DBNObjectNode node) throws DBException {
        if (kind == Kind.MORE) {
            loadNextPage();
        } else if (kind == Kind.FOLDER || kind == Kind.BUCKET) {
            S3FileActions.openFolder(this, window);
        } else if (kind == Kind.TABLE) {
            S3PreviewEditor.open(this);
        } else if (kind == Kind.FILE) {
            S3Preview.Format format = previewFormat();
            if (format != null) {
                S3PreviewEditor.open(this, format);
            } else if (S3LocalPreview.Kind.detect(key) != null) {
                S3FileActions.openContainer(this, window);
            } else if (S3DocumentPreview.Kind.detect(key) != null) {
                S3FileActions.openDocument(this, window);
            } else {
                S3FileActions.openText(this, window);
            }
        } else {
            throw new DBException("This S3 node has no file or table preview");
        }
    }

    @Nullable
    private S3Preview.Format previewFormat() {
        if (kind == Kind.FILE) {
            for (S3Preview.Format format : S3Preview.Format.values()) {
                if (format.accepts(key)) {
                    return format;
                }
            }
        }
        return null;
    }

    @Override
    @NotNull
    public S3Node[] getChildren(@NotNull DBRProgressMonitor monitor) throws DBException {
        int loadGeneration;
        String prefix;
        synchronized (this) {
            loadGeneration = generation;
            prefix = searchPrefix;
        }
        if (children == null && !monitor.isForceCacheUsage()) {
            List<S3Node> loaded = new ArrayList<>();
            String nextToken = "";
            if (kind == Kind.ROOT) {
                for (S3Connection settings : S3Store.load()) {
                    loaded.add(new S3Node(this, Kind.CONNECTION, settings, "", "", settings.name()));
                }
            } else if (kind == Kind.CONNECTION) {
                for (String name : client().listBuckets(monitor)) {
                    loaded.add(new S3Node(this, Kind.BUCKET, connection, name, "", name));
                }
            } else if (kind == Kind.BUCKET || kind == Kind.FOLDER) {
                S3Client.Page page = prefix.isEmpty()
                    ? client().listObjects(monitor, bucket, key, "")
                    : client().listRecursive(monitor, bucket, key + prefix, "");
                addPage(loaded, page, !prefix.isEmpty());
                nextToken = page.continuationToken();
            } else if (kind == Kind.FILE && S3LocalPreview.Kind.detect(key) != null) {
                for (S3LocalPreview.Table entry : S3FileActions.tables(monitor, this)) {
                    loaded.add(new S3Node(this, Kind.TABLE, connection, bucket, key, entry.toString(), entry));
                }
            }
            synchronized (this) {
                if (disposed || loadGeneration != generation) {
                    throw new OperationCanceledException();
                }
                children = List.copyOf(loaded);
                continuationToken = nextToken;
            }
        }
        List<S3Node> cached = children;
        return cached == null ? new S3Node[0] : cached.toArray(S3Node[]::new);
    }

    @Override
    public boolean needsInitialization() {
        return !disposed && allowsChildren() && children == null;
    }

    @Override
    public boolean isDisposed() {
        return disposed;
    }

    @Override
    protected synchronized void dispose(boolean reflect) {
        disposed = true;
        generation++;
        if (children != null) {
            for (S3Node child : children) {
                child.dispose(reflect);
            }
        }
        children = null;
    }

    void loadNextPage() {
        S3BrowserMenu.job(S3Messages.more, monitor -> ((S3Node) getParentNode()).loadMore(monitor));
    }

    void loadMore(@NotNull DBRProgressMonitor monitor) throws DBException {
        List<S3Node> previous = children;
        String token = continuationToken;
        if (previous == null || token.isEmpty()) {
            throw new DBException("S3 listing has no next page. Refresh the folder.");
        }
        String prefix = searchPrefix;
        S3Client.Page page = prefix.isEmpty()
            ? client().listObjects(monitor, bucket, key, token)
            : client().listRecursive(monitor, bucket, key + prefix, token);
        if (page.continuationToken().equals(token)) {
            throw new DBException("S3 repeated a continuation token");
        }
        synchronized (this) {
            if (disposed || children != previous || !continuationToken.equals(token)) {
                throw new OperationCanceledException();
            }
            List<S3Node> loaded = new ArrayList<>(previous);
            loaded.removeIf(node -> node.kind == Kind.MORE);
            addPage(loaded, page, !prefix.isEmpty());
            children = List.copyOf(loaded);
            continuationToken = page.continuationToken();
        }
        notifyRefresh();
    }

    private void addPage(@NotNull List<S3Node> nodes, @NotNull S3Client.Page page, boolean recursive) throws DBException {
        for (S3Client.Entry entry : page.entries()) {
            if (recursive && entry.directory()) {
                continue;
            }
            if (recursive && !entry.key().startsWith(key)) {
                throw new DBException("S3 returned an object outside the searched folder");
            }
            String name = recursive ? entry.key().substring(key.length()) : entry.name();
            nodes.add(new S3Node(this, entry.directory() ? Kind.FOLDER : Kind.FILE, connection, bucket, entry.key(), name));
        }
        if (!page.continuationToken().isEmpty()) {
            nodes.add(new S3Node(this, Kind.MORE, connection, bucket, key, S3Messages.more));
        }
    }

    @NotNull
    String searchPrefix() {
        return searchPrefix;
    }

    synchronized void setSearchPrefix(@NotNull String prefix) {
        searchPrefix = prefix;
        refreshNode(new VoidProgressMonitor(), this);
    }

    @Override
    @NotNull
    public synchronized DBNNode refreshNode(@NotNull DBRProgressMonitor monitor, @Nullable Object source) {
        generation++;
        children = null;
        continuationToken = "";
        notifyRefresh();
        return this;
    }

    void notifyRefresh() {
        UIUtils.asyncExec(() -> {
            var model = getModel();
            if (!disposed && model != null) {
                model.fireNodeEvent(new DBNEvent(this, DBNEvent.Action.UPDATE, DBNEvent.NodeChange.STRUCT_REFRESH, this));
            }
        });
    }

    @NotNull
    S3Client client() throws DBException {
        S3Connection settings = Objects.requireNonNull(connection);
        return new S3Client(settings, S3Store.credentials(settings));
    }
}
