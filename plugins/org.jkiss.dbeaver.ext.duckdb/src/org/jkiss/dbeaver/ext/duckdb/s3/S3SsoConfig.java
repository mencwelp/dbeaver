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

import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class S3SsoConfig implements AutoCloseable {
    private final Path path;

    private S3SsoConfig(@NotNull Path path) {
        this.path = path;
    }

    @NotNull
    static S3SsoConfig create(@NotNull S3Connection connection) throws DBException {
        S3Connection.Sso sso = connection.sso();
        if (sso == null) {
            throw new DBException("SSO configuration is missing");
        }
        String text = "[profile " + connection.cliProfile() + "]\n"
            + "sso_session = " + sso.sessionName() + "\n"
            + "sso_account_id = " + sso.accountId() + "\n"
            + "sso_role_name = " + sso.role() + "\n"
            + "region = " + connection.region() + "\n\n"
            + "[sso-session " + sso.sessionName() + "]\n"
            + "sso_start_url = " + sso.startUrl() + "\n"
            + "sso_region = " + sso.region() + "\n"
            + "sso_registration_scopes = sso:account:access\n";
        Path file = null;
        try {
            file = Files.createTempFile("dbeaver-s3-sso-", ".config");
            Files.writeString(file, text, StandardCharsets.UTF_8);
            return new S3SsoConfig(file);
        } catch (IOException e) {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            throw new DBException("Cannot create the temporary AWS SSO profile", e);
        }
    }

    @NotNull
    Path path() {
        return path;
    }

    @Override
    public void close() throws DBException {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            throw new DBException("Cannot remove the temporary AWS SSO profile: " + path, e);
        }
    }
}
