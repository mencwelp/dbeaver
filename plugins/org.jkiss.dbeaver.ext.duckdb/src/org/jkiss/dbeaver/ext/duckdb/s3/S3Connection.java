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
import org.jkiss.code.Nullable;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public record S3Connection(
    @NotNull String id,
    @NotNull String name,
    @NotNull String region,
    @NotNull String profile,
    @NotNull String bucket,
    boolean useProfile,
    @Nullable Sso sso
) {
    public record Sso(@NotNull String startUrl, @NotNull String region, @NotNull String accountId, @NotNull String role) {
        public Sso {
            try {
                URI uri = URI.create(startUrl);
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() != -1) {
                    throw new IllegalArgumentException("Invalid SSO start URL");
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("SSO start URL must be a valid HTTPS URL without query or fragment");
            }
            if (!region.matches("[a-z]{2}(?:-[a-z]+)+-[0-9]+")) {
                throw new IllegalArgumentException("Invalid SSO region");
            }
            if (!accountId.matches("[0-9]{12}")) {
                throw new IllegalArgumentException("AWS account ID must contain 12 digits");
            }
            if (!role.matches("[A-Za-z0-9_+=,.@-]{1,64}")) {
                throw new IllegalArgumentException("Invalid SSO role name");
            }
        }

        @NotNull
        public String sessionName() {
            return "dbeaver-s3-" + UUID.nameUUIDFromBytes((startUrl + "\n" + region).getBytes(StandardCharsets.UTF_8));
        }
    }

    public S3Connection(
        @NotNull String id, @NotNull String name, @NotNull String region, @NotNull String profile,
        @NotNull String bucket, boolean useProfile
    ) {
        this(id, name, region, profile, bucket, useProfile, null);
    }

    public S3Connection {
        if (id.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("Connection name is required");
        }
        if (!region.matches("[a-z]{2}(?:-[a-z]+)+-[0-9]+")) {
            throw new IllegalArgumentException("Invalid AWS region");
        }
        if (useProfile && profile.isBlank()) {
            throw new IllegalArgumentException("AWS profile is required");
        }
        if (sso != null && !useProfile) {
            throw new IllegalArgumentException("SSO requires profile authentication");
        }
        if (!bucket.isEmpty() && !bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")) {
            throw new IllegalArgumentException("Invalid S3 bucket name");
        }
    }

    @NotNull
    public String cliProfile() {
        return sso == null ? profile : "dbeaver-s3-" + UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8));
    }

    @NotNull
    public String endpoint() {
        return "https://s3." + region + (region.startsWith("cn-") ? ".amazonaws.com.cn" : ".amazonaws.com");
    }
}
