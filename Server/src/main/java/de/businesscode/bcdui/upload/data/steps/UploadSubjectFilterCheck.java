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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.binding.subjectFilter.Connective;
import de.businesscode.bcdui.binding.write.SubjectFilterOnWriteCallback;
import de.businesscode.bcdui.binding.write.WriteProcessingCallback.ROW_TYPE;
import de.businesscode.bcdui.subjectsettings.SecurityException;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.sqlengine.SQLEngine;

/**
 * Checks the values of the file of an upload against the SubjectFilters of its target BindingSet, the same rules as for writing via WrsServlet,
 * see {@link SubjectFilterOnWriteCallback}. Values the server writes are trusted and not checked, see {@link UploadServerValues}.
 * An empty cell is accepted if there is an only allowed value, it is written with it, see {@link UploadServerValues#getAutoFillValues}, otherwise it is "Ambiguous" (unless isNullAllowsAccess).
 * Each row with a value that is not allowed gets an entry with severity ERROR and message {@value #MESSAGE} in bcd_dataupload_validation,
 * so it is skipped by {@link Upload2TargetBs}. An enforced BindingItem which is neither in the file nor has a server value makes each row fail.
 * Rows which already have an error are not checked, their values may not even be castable.
 * Used by {@link UploadBindingItemValidate} to show the issues right away and by {@link Upload2TargetBs} right before writing,
 * as the client decides which steps are run and the target or mapping may have changed in between.
 * Custom steps writing into the target should run it as well.
 */
public class UploadSubjectFilterCheck {

  public static final String MESSAGE = "bcd_validate_notAllowed";
  private static final int DESCR_MAX_LENGTH = 255;
  private static final Logger log = LogManager.getLogger(UploadSubjectFilterCheck.class);

  private final UploadControl uc;
  private final Connection con;
  private final String uploadId;

  /**
   * @param uc
   * @param con connection to the upload tables
   */
  public UploadSubjectFilterCheck(UploadControl uc, Connection con) {
    this.uc = uc;
    this.con = con;
    this.uploadId = uc.getUploadId();
  }

  /**
   * Runs the check, earlier entries of it in bcd_dataupload_validation are replaced
   * @param trustedBRefs BindingItems of the target written with a value from the server, they are not checked, see {@link UploadServerValues#getValues}
   * @param downcastType SQL type a column of the file is cast to when written to the target (index of the column, starting with 0), like in {@link Upload2TargetBs#getDowncastType}
   * @param stepId for error reporting
   * @return number of rows with a value which is not allowed
   */
  public int run(Set<String> trustedBRefs, IntFunction<String> downcastType, String stepId) throws UploadException, SQLException {

    // Remove the result of an earlier run, the check may run several times for an upload
    String delSql = new SQLEngine().transform("#set( $val = $bindings.bcd_dataupload_validation ) DELETE FROM $val.plainTableName WHERE $val.uploadId_ = ? AND $val.message_ = ?");
    try(PreparedStatement ps = this.con.prepareStatement(delSql)) {
      ps.setString(1, uploadId);
      ps.setString(2, MESSAGE);
      ps.executeUpdate();
    }

    // Without a decided target or without SubjectFilters there is nothing to check, Upload2TargetBs does not write into an undecided target
    String targetBsId = uc.getTargetBs();
    if( targetBsId == null || targetBsId.isEmpty() || targetBsId.contains(UploadHeuristic.PARAM_TARGETBS_SEPARATOR) )
      return 0;
    StandardBindingSet targetBs;
    try {
      targetBs = Bindings.getInstance().get(targetBsId, null);
    } catch (Exception ex) {
      throw new UploadException(stepId, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }
    if( targetBs.getSubjectFilters() == null || targetBs.getSubjectFilters().getConnective().getElements().isEmpty() )
      return 0;

    // The write rules of the target's SubjectFilters, BindingItems with a server value are trusted, their file column (if any) is not written
    Set<String> trusted = new HashSet<>(trustedBRefs);
    Connective connective = targetBs.getSubjectFilters().getConnective();
    SubjectFilterOnWriteCallback cb = new SubjectFilterOnWriteCallback(connective);
    cb.setBindingSet(targetBs);
    cb.initialize();
    cb.setTrustedBiIds(trusted);
    Set<String> enforcedBRefs = cb.getEnforcedBiIds();
    if( enforcedBRefs.isEmpty() )
      return 0;

    // The mapped columns of the file holding an enforced BindingItem, trusted ones are not read
    List<BindingItem> columns = new ArrayList<>();
    List<Integer> columnTypes = new ArrayList<>();
    List<Integer> colNumbers = new ArrayList<>(); // 1-based number of the column in the file
    try {
      for( int b = 0; b < uc.getImportColumnCount(); b++ ) {
        String bRef = uc.getMappingBindingItemAttribute(b, "id");
        if( bRef != null && enforcedBRefs.contains(bRef) && ! trusted.contains(bRef) ) {
          BindingItem bi = targetBs.get(bRef);
          columns.add(bi);
          columnTypes.add(bi.getJDBCDataType());
          colNumbers.add(b + 1);
        }
      }
    } catch (Exception ex) {
      throw new UploadException(stepId, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }
    final int mappedCount = columns.size();
    // A violation is reported at the first checked column, 0 if none is mapped
    final int reportColNumber = colNumbers.isEmpty() ? 0 : colNumbers.get(0);
    try {
      // Adds enforced BindingItems which are not mapped, they are empty and are set to the only allowed value, otherwise "Ambiguous" (unless isNullAllowsAccess)
      cb.endHeader(columns, columnTypes, new HashSet<>());
    } catch (Exception ex) {
      throw new UploadException(stepId, UploadException.Reason.SQL_IO_EXCEPTION, ex);
    }

    // Read the values as they would be written into the target, rows with an error are skipped by Upload2TargetBs anyway
    StringBuilder sql = new StringBuilder();
    sql.append("#set( $rowCol = $bindings.bcd_dataupload_rowcol ) ");
    sql.append("#set( $val = $bindings.bcd_dataupload_validation ) ");
    sql.append("SELECT $rowCol.rowNumber");
    for( int i = 0; i < mappedCount; i++ ) {
      int b = colNumbers.get(i) - 1;
      // The value as written by BCD_UPLOAD_2TARGETBS, see UploadNormalization.valueExpression
      sql.append(", CAST( ").append(UploadNormalization.valueExpression(uc, "$rowCol.col_" + (b + 1), downcastType.apply(b))).append(" AS ").append(downcastType.apply(b)).append(" )");
    }
    sql.append(" FROM $rowCol WHERE $rowCol.uploadId = ?");
    if( uc.hasHeaderRow() != null && uc.hasHeaderRow() )
      sql.append(" AND $rowCol.rowNumber > (SELECT min(a.$rowCol.rowNumber_) FROM $rowCol.plainTableName a WHERE a.$rowCol.uploadId_ = $rowCol.uploadId)");
    sql.append(" AND $rowCol.rowNumber NOT IN ( SELECT $val.rowNumber FROM $val WHERE $val.uploadId = $rowCol.uploadId AND $val.severity >= ")
       .append(UploadBindingItemValidate.Severity.ERROR.getValue()).append(" )");

    // Check each row, any exception counts as a violation
    List<Object[]> violations = new LinkedList<>();
    try(PreparedStatement ps = this.con.prepareStatement(new SQLEngine().transform(sql.toString()))) {
      ps.setString(1, uploadId);
      try(ResultSet rs = ps.executeQuery()) {
        while( rs.next() ) {
          int rowNumber = rs.getInt(1);
          List<String> values = new ArrayList<>();
          for( int i = 0; i < mappedCount; i++ )
            values.add(rs.getString(i + 2));
          try {
            cb.endDataRow(ROW_TYPE.I, values, new ArrayList<>());
          } catch (SecurityException ex) {
            // Messages of SubjectFilter violations are meant for the user, like a value not allowed
            String descr = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            violations.add(new Object[] { rowNumber, descr.length() > DESCR_MAX_LENGTH ? descr.substring(0, DESCR_MAX_LENGTH) : descr });
          } catch (Exception ex) {
            // Unexpected, the row is rejected all the same. The details go to the log only, they may hold internals
            log.warn("Upload " + uploadId + ": row " + rowNumber + " could not be checked against the SubjectFilters", ex);
            violations.add(new Object[] { rowNumber, "The row could not be checked against the SubjectFilters" });
          }
        }
      }
    }

    // Write the violations
    if( ! violations.isEmpty() ) {
      String insSql = new SQLEngine().transform("#set( $val = $bindings.bcd_dataupload_validation ) "
          + "INSERT INTO $val.plainTableName ( $val.uploadId_, $val.rowNumber_, $val.colNumber_, $val.severity_, $val.message_, $val.descr_ ) VALUES (?, ?, ?, ?, ?, ?)"); // no aliases in INSERTs due to PostgreSQL
      try(PreparedStatement ps = this.con.prepareStatement(insSql)) {
        for( Object[] v: violations ) {
          ps.setString(1, uploadId);
          ps.setInt(2, (Integer)v[0]);
          ps.setInt(3, reportColNumber);
          ps.setInt(4, UploadBindingItemValidate.Severity.ERROR.getValue());
          ps.setString(5, MESSAGE);
          ps.setString(6, (String)v[1]);
          ps.addBatch();
        }
        ps.executeBatch();
      }
    }

    return violations.size();
  }
}
