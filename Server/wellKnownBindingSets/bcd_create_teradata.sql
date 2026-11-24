/*
  Copyright 2010-2017 BusinessCode GmbH, Germany

  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
*/

-- db properties
DROP TABLE bcd_db_properties;
CREATE TABLE bcd_db_properties
(
  scope   VARCHAR(32) NOT NULL,
  name    VARCHAR(255) NOT NULL,
  "type"  VARCHAR(64) NULL,
  "value" VARCHAR(255) NOT NULL,
  PRIMARY KEY(scope, name)
);

-- i18n
DROP TABLE BCD_I18N CASCADE CONSTRAINTS;
CREATE TABLE BCD_I18N
(
   I18N_KEY    VARCHAR(255),
   I18N_LANG   VARCHAR(255),
   I18N_VALUE  VARCHAR(255),
   PRIMARY KEY(I18N_KEY, I18N_LANG)
);

-- identifier
CREATE TABLE BCD_IDENTIFIER (
  SCOPE VARCHAR(255) PRIMARY KEY,
  LASTID INTEGER DEFAULT 1
);

-- logging
DROP TABLE bcd_log_access;
CREATE MULTISET TABLE bcd_log_access
(
   LOG_TIME         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID       VARCHAR(64),
   PAGE_HASH        VARCHAR(64),
   REQUEST_HASH     VARCHAR(64),
   REQUEST_URL      VARCHAR(2000),
   BINDINGSET_NAME  VARCHAR(255),
   REQUEST_XML      CLOB,
   ROW_COUNT        INTEGER,
   VALUE_COUNT      INTEGER,
   RS_START_TIME    DECIMAL(22,0),
   RS_END_TIME      DECIMAL(22,0),
   WRITE_DURATION   INTEGER,
   EXECUTE_DURATION INTEGER
);

DROP TABLE bcd_log_error;
CREATE MULTISET TABLE bcd_log_error
(
   LOG_TIME     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64)    NULL,
   PAGE_HASH    VARCHAR(64)    NULL,
   REQUEST_HASH VARCHAR(64)    NULL,
   REQUEST_URL  VARCHAR(2000)  NULL,
   LOG_LEVEL    VARCHAR(10)    NULL,
   MESSAGE      CLOB           NULL,
   STACK_TRACE  CLOB           NULL,
   REVISION     VARCHAR(30)    NULL
);

DROP TABLE bcd_log_login;
CREATE MULTISET TABLE bcd_log_login
(
   LOG_TIME     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   USER_AGENT   VARCHAR(1000),
   REMOTE_ADDR  VARCHAR(40),
   USER_NAME    VARCHAR(128),
   LOGIN_RESULT VARCHAR(32),
   SESSION_EXP_TIME  TIMESTAMP DEFAULT NULL
);

DROP TABLE bcd_log_page;
CREATE MULTISET TABLE bcd_log_page
(
   LOG_TIME     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   PAGE_HASH    VARCHAR(64),
   REQUEST_URL  VARCHAR(4000),
   GUI_STATUS   VARCHAR(27000)
);

drop table bcd_log_pageperformance;
CREATE MULTISET TABLE bcd_log_pageperformance
(
   LOG_TIME     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   PAGE_HASH    VARCHAR(64),
   REQUEST_HASH VARCHAR(64),
   REQUEST_URL  VARCHAR(4000),
   DURATION     INTEGER,
   ADD_INFO     VARCHAR(256),
   GUI_STATUS   VARCHAR(27000),
   LOG_NAME     VARCHAR(64)
);

DROP TABLE bcd_log_session;
CREATE MULTISET TABLE bcd_log_session
(
   LOG_TIME     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   USER_AGENT   VARCHAR(1000),
   REMOTE_ADDR  VARCHAR(40),
   SESSION_EXP_TIME TIMESTAMP DEFAULT NULL
);

drop table bcd_log_sql;
CREATE MULTISET TABLE bcd_log_sql
(
   LOG_TIME       TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
   SESSION_ID     VARCHAR(64) DEFAULT NULL,
   PAGE_HASH      VARCHAR(64) DEFAULT NULL,
   REQUEST_HASH   VARCHAR(64) DEFAULT NULL,
   DURATION_MS    INTEGER NOT NULL,
   ROWS_AFFECTED  INTEGER DEFAULT NULL,
   JDBC_METHOD    VARCHAR(32),
   "SQL"          CLOB
);

-- security
DROP TABLE bcd_sec_user;
CREATE TABLE bcd_sec_user
(
  user_id     VARCHAR(128) NOT NULL,
  user_login  VARCHAR(128) NOT NULL,
  name        VARCHAR(128) NOT NULL,
  "password"  VARCHAR(128) NOT NULL,
  password_salt    VARCHAR(64) NOT NULL,
  is_disabled VARCHAR(64),
  PRIMARY KEY (user_id),
  UNIQUE(user_login)
);

DROP TABLE bcd_sec_user_roles;
CREATE TABLE bcd_sec_user_roles
(
   user_id         VARCHAR(128) NOT NULL,
   user_role       VARCHAR(64)  NOT NULL,
   PRIMARY KEY (user_id,  user_role)
);

DROP TABLE bcd_sec_user_settings;
CREATE TABLE bcd_sec_user_settings
(
   user_id         VARCHAR(128) NOT NULL,
   right_type      VARCHAR(64)  NOT NULL,
   right_value     VARCHAR(64)  NOT NULL,
   PRIMARY KEY (user_id, right_type, right_value)
);

DROP TABLE IF EXISTS bcd_sec_role_settings;
CREATE TABLE bcd_sec_role_settings (
  role_name varchar(64) NOT NULL,
  right_type varchar(64) NOT NULL,
  right_value varchar(64),
  PRIMARY KEY(role_name, right_type, right_value)
);

CREATE OR REPLACE VIEW bcd_sec_user_roles_settings AS
-- in addition resolves roles to settings
SELECT
  user_id,
  right_type,
  right_value
FROM bcd_sec_user_settings

UNION ALL

SELECT
  u.user_id user_id,
  rs.right_type right_type,
  rs.right_value right_value
FROM
  BCD_SEC_USER u
  INNER JOIN BCD_SEC_USER_ROLES ur ON (u.user_id = ur.user_id)
  INNER JOIN BCD_SEC_ROLE_SETTINGS rs ON (rs.role_name = ur.user_role)
;

-- tiny url
DROP TABLE bcd_tinyurl_control;
CREATE SET TABLE bcd_tinyurl_control, FALLBACK, NO BEFORE JOURNAL, NO AFTER JOURNAL, CHECKSUM = DEFAULT, DEFAULT MERGEBLOCKRATIO
(
  tiny_url VARCHAR(33),
  long_url CLOB,
  creation_dt DATE NOT NULL,
  last_used_dt DATE NOT NULL
)
UNIQUE PRIMARY INDEX ( tiny_url );

-- vfs
DROP TABLE bcd_virtualFileSystem;
CREATE TABLE bcd_virtualFileSystem
(
   path           VARCHAR(1024) NOT NULL,
   resource_clob  CLOB,
   resource_blob  BLOB,
   is_server      INTEGER         DEFAULT 0 NOT NULL,
   updated_by     VARCHAR(128),
   last_update    TIMESTAMP,
   bcd_userId     VARCHAR(64),
   scope          VARCHAR(255),
   instance       VARCHAR(255),
   meta_data      CLOB,
   required       INTEGER,
   acknowledged   INTEGER,
   PRIMARY KEY (path, is_server, bcd_userId)
)

-- cache
DROP TABLE bcd_cache_scope;
CREATE  TABLE bcd_cache_scope
(
  scope                  VARCHAR(256) NOT NULL UNIQUE,
  scope_last_modified    TIMESTAMP,
  earliest_next_modified TIMESTAMP,
  expires_min_offset_sec INTEGER
);

-- comment
DROP TABLE bcd_comment;
CREATE TABLE bcd_comment
(
   scope             VARCHAR(256),
   instance_id       VARCHAR(256),
   text              VARCHAR(256),
   last_modified_at  timestamp,
   last_modified_by  VARCHAR(256)
);

-- data uploader
DROP TABLE bcd_dataupload_control;
CREATE TABLE bcd_dataupload_control
(
   upload_id          VARCHAR(128)    NOT NULL PRIMARY KEY,
   ts                 TIMESTAMP       NOT NULL,
   commit_ts          TIMESTAMP,
   source_name        VARCHAR(128)    NOT NULL,
   user_id            VARCHAR(128)    NOT NULL,
   user_comment       VARCHAR(4000),
   file_blob          BLOB            NOT NULL,

   -- Data format
   column_count       INTEGER,
   row_count          INTEGER,
   formula_cells      INTEGER,
   decimal_separator  CHAR(1),
   has_header_row     CHAR(1),
   date_format        VARCHAR(16),

   -- CSV imports
   delimiter          CHAR(1),
   column_startings   VARCHAR(256),
   encoding           VARCHAR(20),
   quote_char         VARCHAR(1),

   -- Spreadsheet
   sheet_name         VARCHAR(64),
   sheet_range        VARCHAR(64),

   -- Target BindingSet
   target_bs          VARCHAR(256),
   mapping            CLOB
);

DROP TABLE bcd_dataupload_controlstep;
CREATE TABLE bcd_dataupload_controlstep
(
   upload_id   VARCHAR(128)    NOT NULL,
   ts          TIMESTAMP       NOT NULL,
   user_id     VARCHAR(128)    NOT NULL,
   step        VARCHAR(128)    NOT NULL,
   rc          INTEGER         NOT NULL,
   rc_message  VARCHAR(4000)
);

DROP TABLE bcd_dataupload_rowcol;
CREATE TABLE bcd_dataupload_rowcol
(
   upload_id    VARCHAR(128)   NOT NULL,
   row_number   INTEGER        NOT NULL,
   formula_cols VARCHAR(1000),
   -- 20 columns for the cells of an uploaded row, add more if needed (col_21, ...),
   -- also add them to your copy of bcd_dataupload_rowcol.xml
   -- Teradata has a row-size limit, check it before adding columns or making them longer
   col_1        VARCHAR(1500),
   col_2        VARCHAR(1500),
   col_3        VARCHAR(1500),
   col_4        VARCHAR(1500),
   col_5        VARCHAR(1500),
   col_6        VARCHAR(1500),
   col_7        VARCHAR(1500),
   col_8        VARCHAR(1500),
   col_9        VARCHAR(1500),
   col_10       VARCHAR(1500),
   col_11       VARCHAR(1500),
   col_12       VARCHAR(1500),
   col_13       VARCHAR(1500),
   col_14       VARCHAR(1500),
   col_15       VARCHAR(1500),
   col_16       VARCHAR(1500),
   col_17       VARCHAR(1500),
   col_18       VARCHAR(1500),
   col_19       VARCHAR(1500),
   col_20       VARCHAR(1500)
);

DROP TABLE bcd_dataupload_validation;
CREATE TABLE bcd_dataupload_validation
(
   upload_id   VARCHAR(128)   NOT NULL,
   row_number  INTEGER        NOT NULL,
   col_number  INTEGER        NOT NULL,
   severity    INTEGER        NOT NULL,
   message     VARCHAR(128)   NOT NULL,
   descr       VARCHAR(255)
);

DROP TABLE BCD_FILES_DOWNLOAD;
CREATE TABLE BCD_FILES_DOWNLOAD
(
   ID              VARCHAR(128),
   UUID            VARCHAR(128),
   CREATE_STAMP    TIMESTAMP,
   FILE_NAME       VARCHAR(256),
   REPORT_NAME     VARCHAR(256),
   DOWNLOAD_LINK   VARCHAR(1024),
   DOWNLOAD_COUNT  integer,
   LAST_DOWNLOAD   TIMESTAMP
);

DROP TABLE BCD_MESSAGES;
CREATE TABLE BCD_MESSAGES
(
   MESSAGE_ID        VARCHAR(36),
   SEVERITY          integer,
   MESSAGE           CLOB,
   VALID_FROM        DATE,
   VALID_TO          DATE,
   ANON_ALLOWED      integer DEFAULT 0,
   LAST_MODIFIED     TIMESTAMP,
   LAST_MODIFIED_BY  VARCHAR(255)
);
