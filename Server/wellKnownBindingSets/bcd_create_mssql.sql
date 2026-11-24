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
  scope VARCHAR(32) NOT NULL,
  name VARCHAR(255) NOT NULL,
  "type" VARCHAR(64) NULL,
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
DROP TABLE bcd_log_access CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_access
(
   LOG_TIME         DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID       VARCHAR(64),
   PAGE_HASH        VARCHAR(64),
   REQUEST_HASH     VARCHAR(64),
   REQUEST_URL      VARCHAR(2000),
   BINDINGSET_NAME  VARCHAR(255),
   REQUEST_XML      NVARCHAR(MAX),
   ROW_COUNT        INTEGER,
   VALUE_COUNT      INTEGER,
   RS_START_TIME    BIGINT,
   RS_END_TIME      BIGINT,
   WRITE_DURATION   INTEGER,
   EXECUTE_DURATION INTEGER
);

DROP TABLE bcd_log_error CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_error
(
   LOG_TIME     DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64)    NULL,
   PAGE_HASH    VARCHAR(64)    NULL,
   REQUEST_HASH VARCHAR(64)    NULL,
   REQUEST_URL  VARCHAR(2000)  NULL,
   LOG_LEVEL    VARCHAR(10)    NULL,
   MESSAGE      VARCHAR(MAX)   NULL,
   STACK_TRACE  VARCHAR(MAX)   NULL,
   REVISION     VARCHAR(30)    NULL
);

DROP TABLE bcd_log_login CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_login
(
   LOG_TIME     DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   USER_AGENT   VARCHAR(1000),
   REMOTE_ADDR  VARCHAR(40),
   USER_NAME    VARCHAR(128),
   LOGIN_RESULT VARCHAR(32),
   SESSION_EXP_TIME  DATETIME DEFAULT NULL
);

DROP TABLE bcd_log_page CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_page
(
   LOG_TIME     DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   PAGE_HASH    VARCHAR(64),
   REQUEST_URL  VARCHAR(4000),
   GUI_STATUS   NVARCHAR(MAX)
);

DROP TABLE bcd_log_pageperformance CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_pageperformance
(
   LOG_TIME     DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   PAGE_HASH    VARCHAR(64),
   REQUEST_HASH VARCHAR(64),
   DURATION     INTEGER,
   ADD_INFO     VARCHAR(256),
   REQUEST_URL  VARCHAR(4000),
   GUI_STATUS   NVARCHAR(MAX),
   LOG_NAME     VARCHAR(64)
);

DROP TABLE bcd_log_session CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_session
(
   LOG_TIME     DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID   VARCHAR(64),
   USER_AGENT   VARCHAR(1000),
   REMOTE_ADDR  VARCHAR(40),
   SESSION_EXP_TIME DATETIME DEFAULT NULL
);

DROP TABLE bcd_log_sql CASCADE CONSTRAINTS;
CREATE TABLE bcd_log_sql
(
   LOG_TIME       DATETIME DEFAULT CURRENT_TIMESTAMP,
   SESSION_ID     VARCHAR(64) DEFAULT NULL,
   PAGE_HASH      VARCHAR(64) DEFAULT NULL,
   REQUEST_HASH   VARCHAR(64) DEFAULT NULL,
   DURATION_MS    INTEGER NOT NULL,
   ROWS_AFFECTED  INTEGER DEFAULT NULL,
   JDBC_METHOD    VARCHAR(32),
   "SQL"          VARCHAR(MAX)
);

-- security
DROP TABLE BCD_SEC_USER;
CREATE TABLE BCD_SEC_USER
(
  user_id     VARCHAR(128),
  user_login  VARCHAR(128),
  name        VARCHAR(128),
  password    VARCHAR(128),
  password_salt    VARCHAR(64),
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
CREATE TABLE bcd_tinyurl_control
(
  tiny_url VARCHAR(33) NOT NULL,
  long_url VARCHAR(MAX),
  creation_dt DATE NOT NULL,
  last_used_dt DATE NOT NULL
);
ALTER TABLE bcd_tinyurl_control ADD CONSTRAINT PK_bcd_TINYURL_CONTROL PRIMARY KEY (tiny_url);

-- vfs
-- A primary key (bcd_virtual_file_system_pk) may only be 900 bytes long, we limit path for that
DROP TABLE bcd_virtualFileSystem CASCADE CONSTRAINTS;
CREATE TABLE bcd_virtualFileSystem
(
   path           VARCHAR(850) NOT NULL,
   resource_clob  NVARCHAR(MAX),
   resource_blob  VARBINARY(MAX),
   is_server      INTEGER NOT NULL,
   updated_by     VARCHAR(128),
   last_update    DATETIME,
   bcd_userId     VARCHAR(64),
   scope          VARCHAR(255),
   instance       VARCHAR(255),
   meta_data     NVARCHAR(MAX),
   required       INTEGER,
   acknowledged   INTEGER,
   CONSTRAINT bcd_virtual_file_system_pk UNIQUE (path, is_server, bcd_userId)
);

-- cache
DROP TABLE bcd_cache_scope;
CREATE  TABLE bcd_cache_scope
(
  scope                  VARCHAR(256) NOT NULL UNIQUE,
  scope_last_modified    DATETIME,
  earliest_next_modified DATETIME,
  expires_min_offset_sec INTEGER
);

-- comment
DROP TABLE bcd_comment;
CREATE TABLE bcd_comment
(
   scope             varchar(256),
   instance_id       varchar(256),
   text              varchar(256),
   last_modified_at  DATETIME,
   last_modified_by  varchar(256)
);

-- data uploader
DROP TABLE bcd_dataupload_control;
CREATE TABLE bcd_dataupload_control
(
   upload_id          VARCHAR(128)    NOT NULL PRIMARY KEY,
   ts                 DATETIME        NOT NULL,
   commit_ts          DATETIME,
   source_name        NVARCHAR(128)   NOT NULL,
   user_id            VARCHAR(128)    NOT NULL,
   user_comment       NVARCHAR(4000),
   file_blob          VARBINARY(MAX)  NOT NULL,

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
   sheet_name         NVARCHAR(64),
   sheet_range        VARCHAR(64),

   -- Target BindingSet
   target_bs          VARCHAR(256),
   mapping            NVARCHAR(MAX)
);

DROP TABLE bcd_dataupload_controlstep;
CREATE TABLE bcd_dataupload_controlstep
(
   upload_id   VARCHAR(128)    NOT NULL,
   ts          DATETIME        NOT NULL,
   user_id     VARCHAR(128)    NOT NULL,
   step        VARCHAR(128)    NOT NULL,
   rc          INTEGER         NOT NULL,
   rc_message  NVARCHAR(4000)
);

DROP TABLE bcd_dataupload_rowcol;
CREATE TABLE bcd_dataupload_rowcol
(
   upload_id    VARCHAR(128)   NOT NULL,
   row_number   INTEGER        NOT NULL,
   formula_cols VARCHAR(1000),
   -- 20 columns for the cells of an uploaded row, add more if needed (col_21, ...),
   -- also add them to your copy of bcd_dataupload_rowcol.xml
   col_1        NVARCHAR(4000),
   col_2        NVARCHAR(4000),
   col_3        NVARCHAR(4000),
   col_4        NVARCHAR(4000),
   col_5        NVARCHAR(4000),
   col_6        NVARCHAR(4000),
   col_7        NVARCHAR(4000),
   col_8        NVARCHAR(4000),
   col_9        NVARCHAR(4000),
   col_10       NVARCHAR(4000),
   col_11       NVARCHAR(4000),
   col_12       NVARCHAR(4000),
   col_13       NVARCHAR(4000),
   col_14       NVARCHAR(4000),
   col_15       NVARCHAR(4000),
   col_16       NVARCHAR(4000),
   col_17       NVARCHAR(4000),
   col_18       NVARCHAR(4000),
   col_19       NVARCHAR(4000),
   col_20       NVARCHAR(4000)
);

DROP TABLE bcd_dataupload_validation;
CREATE TABLE bcd_dataupload_validation
(
   upload_id   VARCHAR(128)   NOT NULL,
   row_number  INTEGER        NOT NULL,
   col_number  INTEGER        NOT NULL,
   severity    INTEGER        NOT NULL,
   message     NVARCHAR(128)  NOT NULL,
   descr       NVARCHAR(255)
);

DROP TABLE BCD_FILES_DOWNLOAD;
CREATE TABLE BCD_FILES_DOWNLOAD
(
   ID              VARCHAR(128),
   UUID            VARCHAR(128),
   CREATE_STAMP    DATETIME,
   FILE_NAME       VARCHAR(256),
   REPORT_NAME     VARCHAR(256),
   DOWNLOAD_LINK   VARCHAR(1024),
   DOWNLOAD_COUNT  integer,
   LAST_DOWNLOAD   DATETIME
);

DROP TABLE BCD_MESSAGES;
CREATE TABLE BCD_MESSAGES
(
   MESSAGE_ID        VARCHAR(36),
   SEVERITY          INTEGER,
   MESSAGE           NVARCHAR(MAX),
   VALID_FROM        DATE,
   VALID_TO          DATE,
   ANON_ALLOWED      INTEGER DEFAULT 0,
   LAST_MODIFIED     DATETIME,
   LAST_MODIFIED_BY  VARCHAR2(255)
);
