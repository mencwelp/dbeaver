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
package org.jkiss.dbeaver.ext.duckdb.s3;

import org.eclipse.core.runtime.OperationCanceledException;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class S3BrowserTest extends DBeaverUnitTest {
    private static final S3Connection SETTINGS = new S3Connection("test", "Test", "eu-west-1", "test-profile", "", true);
    private static final S3Credentials CREDENTIALS = new S3Credentials("test-access", "test-secret", "test-session");

    @Test
    void decodesKeysWithoutLosingLiteralPlusOrPercentCharacters() throws Exception {
        FakeClient client = new FakeClient("""
            {"CommonPrefixes":[{"Prefix":"folder%2B%25%20name/"}],
             "Contents":[{"Key":"a%2Bb%25%20%C5%82.csv","Size":20}],"IsTruncated":false}
            """);

        S3Client.Page page = client.listObjects(new VoidProgressMonitor(), "example-bucket", "", "");

        assertEquals("folder+% name/", page.entries().get(0).key());
        assertEquals("a+b% \u0142.csv", page.entries().get(1).key());
    }

    @Test
    void recursivePrefixSearchIncludesAnExactFileMatchWithoutRequestingDelimiter() throws Exception {
        FakeClient client = new FakeClient("""
            {"Contents":[{"Key":"folder%2Freport.csv","Size":20},
             {"Key":"folder%2Freport.csv%2F","Size":0}],"IsTruncated":false}
            """);

        S3Client.Page page = client.listRecursive(new VoidProgressMonitor(), "example-bucket", "folder/report.csv", "");

        assertEquals(2, page.entries().size());
        assertTrue(page.entries().stream().anyMatch(entry -> entry.key().equals("folder/report.csv") && !entry.directory()));
        assertFalse(client.calls.getFirst().contains("--delimiter"));
        assertTrue(client.calls.getFirst().containsAll(List.of("--prefix", "folder/report.csv")));
    }

    @Test
    void countsMatchingFilesAcrossPagesWithoutCountingFolderMarkers() throws Exception {
        FakeClient client = new FakeClient(
            """
            {"Contents":[{"Key":"data%2F2026%2F","Size":0},{"Key":"data%2F2026%2Fa.csv","Size":5}],
             "IsTruncated":true,"NextContinuationToken":"next"}
            """,
            """
            {"Contents":[{"Key":"data%2F2026%2Fnested%2Fb.csv","Size":5}],"IsTruncated":false}
            """
        );

        assertEquals(2, client.countFiles(new VoidProgressMonitor(), "example-bucket", "data/2026/"));
        assertTrue(client.calls.get(1).containsAll(List.of("--continuation-token", "next", "--prefix", "data/2026/")));
        assertFalse(client.calls.getFirst().contains("--delimiter"));
    }

    @Test
    void countReportsPaginationLoopsAndCancellation() {
        FakeClient repeating = new FakeClient(
            "{\"Contents\":[],\"IsTruncated\":true,\"NextContinuationToken\":\"same\"}",
            "{\"Contents\":[],\"IsTruncated\":true,\"NextContinuationToken\":\"same\"}"
        );
        assertThrows(DBException.class,
            () -> repeating.countFiles(new VoidProgressMonitor(), "example-bucket", "data/"));
        VoidProgressMonitor canceled = new VoidProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return true;
            }
        };
        assertThrows(OperationCanceledException.class,
            () -> new FakeClient().countFiles(canceled, "example-bucket", "data/"));
    }

    @Test
    void folderPreviewReadsAllPagesButOnlyDirectFilesOfSelectedFormat() throws Exception {
        FakeClient client = new FakeClient(
            """
            {"CommonPrefixes":[{"Prefix":"data/child/"}],"Contents":[
             {"Key":"data/","Size":0},{"Key":"data/first.csv","Size":5},
             {"Key":"data/other.parquet","Size":20}],"IsTruncated":true,"NextContinuationToken":"next+/="}
            """,
            """
            {"Contents":[{"Key":"data/second.CSV","Size":5},{"Key":"data/child/hidden.csv","Size":5}],
             "IsTruncated":false}
            """
        );

        List<String> files = S3Preview.files(new VoidProgressMonitor(), client, "example-bucket", "data/", true, S3Preview.Format.CSV);

        assertEquals(List.of("data/first.csv", "data/second.CSV"), files);
        assertTrue(client.calls.get(1).containsAll(List.of("--continuation-token", "next+/=")));
        assertTrue(client.calls.getFirst().containsAll(List.of("--delimiter", "/", "--no-paginate")));
    }

    @Test
    void compressedJsonJsonLinesAndCsvAreRecognizedForFileAndFolderPreviews() throws Exception {
        assertTrue(S3Preview.Format.JSON.accepts("data.JSON.GZ"));
        assertTrue(S3Preview.Format.JSONL.accepts("data.ndjson.gz"));
        assertTrue(S3Preview.Format.JSONL.accepts("data.jsonl.gz"));
        assertTrue(S3Preview.Format.CSV.accepts("data.csv.gz"));
        assertFalse(S3Preview.Format.JSON.accepts("data.json.gz.backup"));
        assertFalse(S3Preview.Format.PARQUET.accepts("data.parquet.gz"));
        assertEquals(List.of("data.json.gz"), S3Preview.files(new VoidProgressMonitor(),
            new FakeClient(), "example-bucket", "data.json.gz", false, S3Preview.Format.JSON));
        FakeClient client = new FakeClient("""
            {"Contents":[{"Key":"data%2Ffirst.json.gz","Size":5},{"Key":"data%2Fplain.json","Size":5},
             {"Key":"data%2Fchild%2Fnested.json.gz","Size":5},{"Key":"data%2Fother.jsonl.gz","Size":5}],
             "IsTruncated":false}
            """);
        assertEquals(List.of("data/first.json.gz", "data/plain.json"), S3Preview.files(
            new VoidProgressMonitor(), client, "example-bucket", "data/", true, S3Preview.Format.JSON));
    }

    @Test
    void singleFilePreviewDoesNotRequireBucketListingPermissions() throws Exception {
        FakeClient client = new FakeClient();

        assertEquals(List.of("data/test.parquet"), S3Preview.files(
            new VoidProgressMonitor(), client, "example-bucket", "data/test.parquet", false, S3Preview.Format.PARQUET));
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void rejectsIncompleteOrRepeatingPaginationInsteadOfSilentlyDroppingObjects() {
        FakeClient incomplete = new FakeClient("""
            {"Contents":[],"IsTruncated":true}
            """);
        assertThrows(DBException.class, () -> incomplete.listObjects(new VoidProgressMonitor(), "example-bucket", "", ""));

        FakeClient repeating = new FakeClient(
            """
            {"Contents":[],"IsTruncated":true,"NextContinuationToken":"same"}
            """,
            """
            {"Contents":[],"IsTruncated":true,"NextContinuationToken":"same"}
            """
        );
        assertThrows(DBException.class, () -> S3Preview.files(
            new VoidProgressMonitor(), repeating, "example-bucket", "", true, S3Preview.Format.CSV));
    }

    @Test
    void preventsFilenameSQLInjectionAndWildcardExpansion() {
        String sql = S3Preview.selectSQL("example-bucket", List.of("data/a'*?[].csv"), S3Preview.Format.CSV, 25);

        assertTrue(sql.contains("'s3://example-bucket/data/a''[*][?][[][]].csv'"));
        assertTrue(sql.endsWith("LIMIT 26"));
        assertThrows(IllegalArgumentException.class, () -> S3Preview.selectSQL(
            "example-bucket", List.of("test.csv"), S3Preview.Format.CSV, 0));
    }

    @Test
    void selectedProfileDoesNotInheritOtherCredentialsOrCustomEndpoints() throws Exception {
        FakeClient client = new FakeClient();
        Map<String, String> environment = new HashMap<>(Map.of(
            "AWS_ACCESS_KEY_ID", "unrelated",
            "AWS_SECRET_ACCESS_KEY", "unrelated",
            "AWS_SESSION_TOKEN", "unrelated",
            "AWS_ENDPOINT_URL", "https://not-amazon.invalid",
            "AWS_PROFILE", "different-profile"
        ));

        client.environment(environment);

        assertFalse(environment.containsKey("AWS_ACCESS_KEY_ID"));
        assertFalse(environment.containsKey("AWS_SECRET_ACCESS_KEY"));
        assertFalse(environment.containsKey("AWS_SESSION_TOKEN"));
        assertFalse(environment.containsKey("AWS_ENDPOINT_URL"));
        assertFalse(environment.containsKey("AWS_PROFILE"));
        assertEquals("true", environment.get("AWS_IGNORE_CONFIGURED_ENDPOINT_URLS"));
    }

    @Test
    void limitsPreviewRowsAndClosesJDBCResources() throws Exception {
        Driver driver = mock(Driver.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet result = mock(ResultSet.class);
        ResultSetMetaData metadata = mock(ResultSetMetaData.class);
        when(driver.connect(eq("jdbc:duckdb:"), any())).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.getConnection()).thenReturn(connection);
        when(statement.executeQuery(anyString())).thenReturn(result);
        when(result.getMetaData()).thenReturn(metadata);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn("ID");
        when(result.next()).thenReturn(true, true, true, false);
        when(result.getString(1)).thenReturn("1", "2");

        S3Preview.Data data = S3Preview.read(new VoidProgressMonitor(), driver, SETTINGS, CREDENTIALS,
            "example-bucket", List.of("data/test.csv"), S3Preview.Format.CSV, 2);

        assertEquals(2, data.rows().size());
        assertTrue(data.hasMore());
        verify(statement).executeQuery(S3Preview.selectSQL(
            "example-bucket", List.of("data/test.csv"), S3Preview.Format.CSV, 2));
        verify(result).close();
        verify(statement, times(2)).close();
        verify(connection).close();
        verify(statement, never()).execute(startsWith("INSTALL"));
    }

    @Test
    void installsOfficialExtensionOnlyWhenMissing() throws Exception {
        Driver driver = mock(Driver.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet result = mock(ResultSet.class);
        ResultSetMetaData metadata = mock(ResultSetMetaData.class);
        when(driver.connect(anyString(), any())).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.getConnection()).thenReturn(connection);
        when(statement.execute("LOAD httpfs")).thenThrow(
            new SQLException("IO Error: Extension \"httpfs.duckdb_extension\" not found.")).thenReturn(false);
        when(statement.executeQuery(anyString())).thenReturn(result);
        when(result.getMetaData()).thenReturn(metadata);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn("ID");

        S3Preview.read(new VoidProgressMonitor(), driver, SETTINGS, CREDENTIALS,
            "example-bucket", List.of("test.csv"), S3Preview.Format.CSV, 2);

        var order = inOrder(statement);
        order.verify(statement).execute("LOAD httpfs");
        order.verify(statement).execute("INSTALL httpfs FROM 'https://extensions.duckdb.org'");
        order.verify(statement).execute("LOAD httpfs");
    }

    @Test
    void extensionInstallationDoesNotReuseTheStatementClosedByLoadFailure() throws Exception {
        Driver driver = mock(Driver.class);
        Connection connection = mock(Connection.class);
        Statement query = mock(Statement.class);
        Statement probe = mock(Statement.class);
        Statement install = mock(Statement.class);
        Statement load = mock(Statement.class);
        ResultSet result = mock(ResultSet.class);
        ResultSetMetaData metadata = mock(ResultSetMetaData.class);
        when(driver.connect(anyString(), any())).thenReturn(connection);
        when(query.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(query, probe, install, load);
        when(probe.execute("LOAD httpfs")).thenThrow(new SQLException("Extension \"httpfs\" not found."));
        when(query.executeQuery(anyString())).thenReturn(result);
        when(result.getMetaData()).thenReturn(metadata);
        when(metadata.getColumnCount()).thenReturn(1);
        when(metadata.getColumnLabel(1)).thenReturn("ID");

        S3Preview.read(new VoidProgressMonitor(), driver, SETTINGS, CREDENTIALS, "example-bucket",
            List.of("test.csv"), S3Preview.Format.CSV, 10);

        verify(probe).close();
        verify(install).execute("INSTALL httpfs FROM 'https://extensions.duckdb.org'");
        verify(load).execute("LOAD httpfs");
        verify(query, never()).execute(startsWith("LOAD"));
    }

    @Test
    void doesNotExposeCredentialsWhenSecretStatementFails() throws Exception {
        Driver driver = mock(Driver.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(driver.connect(anyString(), any())).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.getConnection()).thenReturn(connection);
        when(statement.execute(startsWith("CREATE SECRET"))).thenThrow(new SQLException("LINE 1: test-secret test-session"));

        DBException exception = assertThrows(DBException.class, () -> S3Preview.read(
            new VoidProgressMonitor(), driver, SETTINGS, CREDENTIALS, "example-bucket",
            List.of("test.csv"), S3Preview.Format.CSV, 10));

        assertFalse(exception.getMessage().contains("test-secret"));
        assertFalse(exception.getMessage().contains("test-session"));
        assertNull(exception.getCause());
        verify(statement, never()).executeQuery(anyString());
        verify(connection).close();
    }

    private static final class FakeClient extends S3Client {
        private final ArrayDeque<String> responses;
        private final List<List<String>> calls = new ArrayList<>();

        private FakeClient(String... responses) {
            super(SETTINGS, null);
            this.responses = new ArrayDeque<>(List.of(responses));
        }

        @Override
        @NotNull
        protected String execute(
            @NotNull DBRProgressMonitor monitor,
            @NotNull List<String> arguments,
            @NotNull Duration timeout
        ) {
            calls.add(List.copyOf(arguments));
            return responses.removeFirst();
        }

        private void environment(Map<String, String> environment) throws DBException {
            prepareEnvironment(environment);
        }
    }
}
