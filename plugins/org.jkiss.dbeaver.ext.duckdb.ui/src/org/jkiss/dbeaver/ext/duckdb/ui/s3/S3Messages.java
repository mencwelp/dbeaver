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

import org.eclipse.osgi.util.NLS;

public class S3Messages extends NLS {
    public static String title;
    public static String description;
    public static String add;
    public static String edit;
    public static String remove;
    public static String remove_confirm;
    public static String refresh;
    public static String login;
    public static String login_done;
    public static String more;
    public static String prefix_search;
    public static String prefix_description;
    public static String prefix_clear;
    public static String prefix_label;
    public static String count_files;
    public static String count_confirm;
    public static String count_result;
    public static String preview_csv;
    public static String preview_parquet;
    public static String name;
    public static String region;
    public static String bucket;
    public static String bucket_hint;
    public static String authentication;
    public static String profile_auth;
    public static String sso_auth;
    public static String sso_start_url;
    public static String sso_start_hint;
    public static String sso_region;
    public static String sso_account;
    public static String sso_role;
    public static String key_auth;
    public static String profile;
    public static String profile_loading;
    public static String profile_load_failed;
    public static String access_key;
    public static String secret_key;
    public static String session_token;
    public static String readonly;
    public static String row_limit;
    public static String limit_hint;
    public static String filter;
    public static String cancel;
    public static String loading;
    public static String loaded;
    public static String limited;
    public static String local_filter;
    public static String failed;
    public static String cancelled;
    public static String native_approval;
    public static String preview_format;
    public static String preview_text;
    public static String preview_table;
    public static String browse_tables;
    public static String choose_format;
    public static String choose_table;
    public static String binary;
    public static String invalid_syntax;
    public static String download_file;
    public static String download_folder;
    public static String download_done;
    public static String download_replace;
    public static String download_directory;
    public static String properties;
    public static String object_info;
    public static String markdown_preview;
    public static String markdown_source;
    public static String markdown_hint;
    public static String markdown_unavailable;
    public static String markdown_link_failed;
    public static String document_hint;
    public static String document_previous;
    public static String document_next;
    public static String document_page;
    public static String docx_hint;
    public static String docx_preview;

    static {
        initializeMessages(S3Messages.class.getName(), S3Messages.class);
    }

    private S3Messages() {
    }
}
