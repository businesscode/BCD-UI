/*
  Copyright 2010-2026 BusinessCode GmbH, Germany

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
package de.businesscode.bcdui.upload.data.steps;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;

import de.businesscode.bcdui.binding.BindingUtils;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.binding.exc.BindingException;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.sqlengine.SQLEngine;

/**
 * This class applies all validations which are possible based on the assigned BindingSet i.e. entries in mapping
 * Validation issues are written to bcd_dataupload_validation
 */
public class UploadBindingItemValidate implements IUploadStep {

  public static String STEP_ID = "BCD_UPLOAD_BIVALIDATE";

  public static enum Severity {
    OK(0), INFO(2), WARNING(4), ERROR(8), SEVERE(16);
    private final int value;
    Severity(int value) { this.value = value; }
    public int getValue() { return this.value; }
  }
  public static enum Check {
    IS_INTEGER("bcd_is_integer(", ") = ", "bcd_validate_noInteger", "Not an integer number"),
    IS_NUMBER("bcd_is_number(", ") = ", "bcd_validate_noNumber", "Not a number"),
    IS_DATE("bcd_is_date(", ") = ", "bcd_validate_noDate", "Not a date"),
    IS_TIMESTAMP("bcd_is_timestamp(", ") = ", "bcd_validate_noTimestamp", "Not a timestamp"),
    NOT_NULL("CASE WHEN ", " IS NULL THEN 1 ELSE 0 END = ", "bcd_validate_null", "Value is empty"),
    MAX_LENGTH("LENGTH(", ") > ", "bcd_validate_tooLong", "Value too long"),
    IS_UNIQUE("SUM(1) OVER ( PARTITION BY ", " ) ", "bcd_validate_notUnique", "Value not unique"),
    UNKOWN_TYPE("(", ") IS NULL OR 1=", "bcd_validate_typeNotSupported", "Unsupported Binding-Item type");
    private final String pre, post, message,descr;
    Check(String pre, String post, String message, String descr) {
      this.pre = pre;
      this.post = post;
      this.message = message;
      this.descr = descr;
    }
    public String getFct(String col) { return pre+col+post; }
    public String getFct(String col, int comp) { return pre+col+post+comp; }
    public String getMsg() { return message; }
    public String getDescr() { return descr; }
  }


  protected int errorCount = 0;
  protected final String skipHeader;
  protected final UploadControl uc;
  protected final Connection con;
  protected final String uploadId;
  protected final int colCount;
  protected final String userId;

  /**
   * Constructor
   * @param uploadControl
   * @param userId
   * @throws Exception
   */
  public UploadBindingItemValidate(UploadControl uploadControl, String userId) throws UploadException {
    this.uc = uploadControl;
    this.userId = userId;
    this.uploadId = uc.getUploadId();
    this.colCount = uc.getImportColumnCount();
    this.skipHeader = (uc.hasHeaderRow() != null && uc.hasHeaderRow()) ? " AND $rowCol.rowNumber > (SELECT min(a.$rowCol.rowNumber_) FROM $rowCol.plainTableName a WHERE a.$rowCol.uploadId_ = $rowCol.uploadId) " : "";
    con = UploadControl.getManagedUploadConnection(STEP_ID);
  }

  /**
   *
   * @throws Exception
   */
  @Override
  public void process() throws UploadException, SQLException {
    // The step can be run again after the mapping changed (BCD_UPLOAD_MAPPING), issues of an earlier run do not apply anymore.
    // Only its own messages are removed, other steps may write to bcd_dataupload_validation as well
    deleteEarlierIssues();

    // BindingItems the server writes, a mapped column of the file for them is not written and thus not checked, see UploadServerValues
    UploadServerValues serverValuesStep = UploadServerValues.forUpload(uc, userId);
    StandardBindingSet targetBs = getDecidedTargetBs();
    Set<String> serverBRefs = new HashSet<>();
    if( targetBs != null ) {
      try {
        serverBRefs = serverValuesStep.getValues(targetBs, UploadMapping.getMappedBRefs(uc)).keySet();
      } catch (UnsupportedOperationException ex) {
        // A write callback declares BindingItems it sets but cannot provide their values for an upload
        uc.addStepResult(STEP_ID, UploadControl.ReturnCode.ERROR, new JsonLiteral().set("error", ex.getMessage()).set("errorCount", 0).toJSONString());
        return;
      }
    }

    // Validating makes only sense for a complete mapping: a decided target, at least one mapped column and all mandatory columns given,
    // otherwise the result would be incomplete. The user completes the mapping first (BCD_UPLOAD_MAPPING), the step is then run again
    String incomplete = getIncompleteMapping(serverBRefs);
    if(incomplete != null) {
      uc.addStepResult(STEP_ID, UploadControl.ReturnCode.ERROR, new JsonLiteral().set("error", incomplete).set("errorCount", 0).toJSONString());
      return;
    }

    // Empty cells of columns limited by SubjectFilters are written with the only allowed value by BCD_UPLOAD_2TARGETBS, so they are not reported as empty
    Set<String> autoFillBRefs = UploadServerValues.getAutoFillValues(targetBs).keySet();

    List<Integer> keyCols = new LinkedList<>();

    for(int colNum = 1; colNum <= colCount; colNum++) {

      // Not written, the server value wins
      if( serverBRefs.contains(uc.getMappingBindingItemAttribute(colNum - 1, "id")) )
        continue;

      // Default is VARCHAR
      int type = Types.VARCHAR;
      String typeName = uc.getMappingBindingItemAttribute(colNum - 1, Bindings.jdbcDataTypeNameAttribute);
      try {
        type = Types.class.getField(typeName).getInt(null);
      } catch(NoSuchFieldException | IllegalAccessException ex) {
        // Keep default
      }

      // JDBC data types
      // Integer
      if(type == Types.INTEGER) {
        errorCount += applyCheck(colNum, Check.IS_INTEGER, 0);
      }
      // Other numbers
      else if( BindingUtils.isNumeric(type) ) {
        errorCount += applyCheck(colNum, Check.IS_NUMBER, 0);
      }
      // Date
      else if(type == Types.DATE) {
        errorCount += applyCheck(colNum, Check.IS_DATE, 0);
      }
      // Date-Time
      else if(type == Types.TIMESTAMP) {
        errorCount += applyCheck(colNum, Check.IS_TIMESTAMP, 0);
      }
      // Unkown Type ( ignore CHAR types )
      else if(type != Types.VARCHAR && type != Types.CHAR) {
        errorCount += applyCheck(colNum, Check.UNKOWN_TYPE, 1);
        break;
      }

      // JDBC Display size, the maximum length of text columns only. For other types it is a formatting width (like 7 for an Oracle DATE),
      // they are covered by the type checks above. 0 means unknown, like VARCHAR on DuckDB, there a maximum length needs to be set in the BindingSet
      if(type == Types.VARCHAR || type == Types.CHAR) {
        String displaySizeString = uc.getMappingBindingItemAttribute(colNum - 1, Bindings.jdbcColumnDisplaySizeAttribute);
        try {
          int displaySize = Integer.parseInt(displaySizeString);
          if(displaySize > 0)
            errorCount += applyCheck(colNum, Check.MAX_LENGTH, displaySize);
        } catch (Exception e) {
          // No check possible
        }
      }

      // Not null, unless an empty value gets the only value allowed by the SubjectFilters when written
      String nullableString = uc.getMappingBindingItemAttribute(colNum - 1, Bindings.jdbcNullableAttribute);
      try {
        boolean nullable = Integer.parseInt(nullableString) > 0;
        if(!nullable && ! autoFillBRefs.contains(uc.getMappingBindingItemAttribute(colNum - 1, "id")))
          errorCount += applyCheck(colNum, Check.NOT_NULL, 1);
      } catch (Exception e) {
        // No check possible
      }

      // Is key for uniqueness check below
      String isKeyString = uc.getMappingBindingItemAttribute(colNum - 1, Bindings.keyAttributeName);
      try {
        boolean isKey = Integer.parseInt(isKeyString) > 0;
        if(isKey)
          keyCols.add(colNum);
      } catch (Exception e) {
        // No check possible
      }
    }

    // Uniqueness check over all key columns
    if(keyCols.size() > 0) {
      Check check = Check.IS_UNIQUE;
      String firstkeyCol = keyCols.get(0).toString();
      StringBuilder allKeyColsSb = new StringBuilder();
      for(Integer kc: keyCols)
        allKeyColsSb.append(", $rowCol.col_"+kc);
      String allKeyCols = allKeyColsSb.substring(1);
      StringBuilder checkSQL = new StringBuilder();
      checkSQL.append("#set( $rowCol = $bindings.bcd_dataupload_rowcol ) ");
      checkSQL.append("#set( $val = $bindings.bcd_dataupload_validation) ");
      checkSQL.append("  INSERT INTO $val.plainTableName ( $val.uploadId_ , $val.rowNumber_, $val.colNumber_, $val.severity_, $val.message_, $val.descr_ ) "); // no aliases in INSERTs due to PostgreSQL
      checkSQL.append("  SELECT ui, rn, cn, sv, ms, descr FROM ( ");
      checkSQL.append("  SELECT $rowCol.uploadId as ui, $rowCol.rowNumber as rn, ");
      checkSQL.append(firstkeyCol).append(" as cn, ").append(Severity.ERROR.getValue()).append(" as sv , '").append(check.getMsg()).append("' as ms, '").append(check.getDescr()).append("' as descr, ");
      checkSQL.append(check.getFct(allKeyCols)).append(" as cnt ");
      checkSQL.append("  FROM $rowCol WHERE ").append(" $rowCol.uploadId = ?");
      checkSQL.append(skipHeader);
      checkSQL.append(") WHERE cnt > 1");
      String sql = new SQLEngine().transform(checkSQL.toString());
      try (PreparedStatement testPs = con.prepareStatement(sql) ) {
        testPs.setString(1, uploadId);
        errorCount += testPs.executeUpdate();
      }
    }

    // Values not allowed by the SubjectFilters of the target, run after the checks above as it skips rows with errors, values from the server are trusted.
    // Upload2TargetBs checks again right before writing, here it is for showing the issues right away
    errorCount += new UploadSubjectFilterCheck(uc, con).run(serverBRefs,
        b -> uc.getMappingBindingItemAttribute(b, Bindings.jdbcDataTypeNameAttribute), STEP_ID);

    // Write back the step
    UploadControl.ReturnCode stepRc = errorCount > 0 ? UploadControl.ReturnCode.WARN : UploadControl.ReturnCode.OK;
    uc.addStepResult(STEP_ID, stepRc, new JsonLiteral().set("errorCount", errorCount).toJSONString());
  }

  /**
   * @param filledBRefs BindingItems which get a value from the server, see UploadServerValues
   * @return why the mapping is not complete for validation, null if it is: no decided target, no mapped column or mandatory columns without value (see UploadMapping)
   * @throws UploadException
   */
  protected String getIncompleteMapping(Set<String> filledBRefs) throws UploadException {
    String targetBsId = uc.getTargetBs();
    if( targetBsId == null || targetBsId.isEmpty() || targetBsId.contains(UploadHeuristic.PARAM_TARGETBS_SEPARATOR) )
      return "No target decided";
    boolean anyMapped = false;
    for(int col = 0; col < colCount && ! anyMapped; col++)
      anyMapped = ! uc.getMappingBindingItemAttribute(col, "id").isEmpty();
    if( ! anyMapped )
      return "No column mapped";
    try {
      List<String> missing = UploadMapping.getMissingColumns(uc, Bindings.getInstance().get(targetBsId, null), filledBRefs);
      return missing.isEmpty() ? null : "Mandatory columns not mapped: " + String.join(", ", missing);
    } catch (BindingException ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }
  }

  /**
   * @return the target of the upload, null if it is not decided yet
   * @throws UploadException
   */
  protected StandardBindingSet getDecidedTargetBs() throws UploadException {
    String targetBsId = uc.getTargetBs();
    if( targetBsId == null || targetBsId.isEmpty() || targetBsId.contains(UploadHeuristic.PARAM_TARGETBS_SEPARATOR) )
      return null;
    try {
      return Bindings.getInstance().get(targetBsId, null);
    } catch (BindingException ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }
  }

  /**
   * Removes the issues written by an earlier run of this step for the upload, identified by the messages of {@link Check}
   * @throws SQLException
   */
  protected void deleteEarlierIssues() throws SQLException {
    StringBuilder delSQL = new StringBuilder("#set( $val = $bindings.bcd_dataupload_validation ) DELETE FROM $val.plainTableName WHERE $val.uploadId_ = ? AND $val.message_ IN (");
    for(int c = 0; c < Check.values().length; c++)
      delSQL.append(c > 0 ? ", ?" : "?");
    delSQL.append(")");
    try (PreparedStatement delPs = con.prepareStatement(new SQLEngine().transform(delSQL.toString()))) {
      int p = 1;
      delPs.setString(p++, uploadId);
      for(Check check: Check.values())
        delPs.setString(p++, check.getMsg());
      delPs.executeUpdate();
    }
  }

  protected int applyCheck(int colNum, Check check, int comp) throws SQLException {
    int errors;
    // The value as written by BCD_UPLOAD_2TARGETBS, like a DATE without the time part of an Excel date-time
    String colExpr = UploadNormalization.valueExpression(uc, "$rowCol.col_"+colNum, uc.getMappingBindingItemAttribute(colNum - 1, Bindings.jdbcDataTypeNameAttribute));
    StringBuilder checkSQL = new StringBuilder();
    checkSQL.append("#set( $rowCol = $bindings.bcd_dataupload_rowcol ) ");
    checkSQL.append("#set( $val = $bindings.bcd_dataupload_validation) ");
    checkSQL.append("  INSERT INTO $val.plainTableName ( $val.uploadId_ , $val.rowNumber_, $val.colNumber_, $val.severity_, $val.message_, $val.descr_ ) "); // no aliases in INSERTs due to PostgreSQL
    checkSQL.append("  SELECT $rowCol.uploadId, $rowCol.rowNumber, ");
    checkSQL.append(colNum).append(", ").append(Severity.ERROR.getValue()).append(", '").append(check.getMsg()).append("', '").append(check.getDescr()).append("'");
    checkSQL.append("  FROM $rowCol WHERE ").append(check.getFct(colExpr, comp)).append(" AND $rowCol.uploadId = ?");
    checkSQL.append(skipHeader);
    String sql = new SQLEngine().transform(checkSQL.toString());
    try (PreparedStatement testPs = con.prepareStatement(sql) ) {
      testPs.setString(1, uploadId);
      errors = testPs.executeUpdate();
    }
    return errors;
  }
}
