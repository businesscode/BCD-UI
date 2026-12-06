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
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;

import de.businesscode.bcdui.binding.StandardBindingSet;
import org.apache.commons.lang3.math.NumberUtils;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.BindingSet;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.exc.BindingException;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadControl.ReturnCode;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.sqlengine.SQLEngine;
import de.businesscode.util.jdbc.Closer;

/**
 * This class tries to guess the data content semantics in bcd_dataupload_rowcol and updates bcd_dataupload_control
 * 1. Does the data have a header
 * 2. What data types do the columns have
 * 3. Which columns are dimensions and which metrics
 * 4. In what format are numbers given
 * 5. How would the data match against allowed BindingSets or a given BindingSet,
 * we choose the BindingSet where most number of columns match and were all mandatory columns could be matched.
 * A single given BindingSet (chosen by the user) is always taken. Only columns whose header matches a BindingItem's id or caption are mapped,
 * for a file without header row the columns are mapped by position. Mandatory columns (key or not nullable) without a column are listed in missingColumns.
 * The mapping is a proposal, the user can change target and mapping with BCD_UPLOAD_MAPPING
 */
public class UploadHeuristic implements IUploadStep {

  public static String STEP_ID = "BCD_UPLOAD_HEURISTIC";

  public static final float DIST_THRESHOLD = 0.2f;
  public static final float ISNUM_THRESHOLD = 0.9f;
  public static final String PARAM_TARGETBS_SEPARATOR = ",";
  protected final UploadControl uc;
  protected final String uploadId;
  protected final String userId;
  protected final List<String> allowedTargetBs;

  /**
   * Constructor
   * @param uc
   * @param userId
   * @throws Exception
   */
  public UploadHeuristic(UploadControl uc, String userId) throws Exception {

    allowedTargetBs = new LinkedList<>();
    String targetBindingSets = uc.getTargetBs();
    if(targetBindingSets != null)
      allowedTargetBs.addAll(Arrays.asList(targetBindingSets.split(PARAM_TARGETBS_SEPARATOR)));
    allowedTargetBs.replaceAll(String::trim);

    this.userId = userId;
    this.uc = uc;
    this.uploadId = uc.getUploadId();
  }

  /**
   * Go
   * @throws Exception
   */
  @Override
  public void process() throws UploadException, SQLException {
    final int importColumnCount = uc.getImportColumnCount();
    Connection con = UploadControl.getManagedUploadConnection(STEP_ID);
    ResultSet frRs = null, cdRs = null;
    PreparedStatement frPs = null, cdPs = null;
    boolean hasHeaderRow = false;
    try {
      // Header row?
      // If the last cell in the first row is not numeric, we assume a header row
      // TODO Detect header row also, if first row has nonNumeric but second has
      SQLEngine frSqlEngine = new SQLEngine();
      String transFrSelectSql = frSqlEngine.transform(getSelectFirstRowSql(importColumnCount));
      frPs = con.prepareStatement(transFrSelectSql);
      frPs.setString(1, uploadId);
      frPs.setString(2, uploadId);
      frRs = frPs.executeQuery();
      if(frRs.next()) {
        String lastCellFirstRow = frRs.getString(frSqlEngine.getIndex("col_"+importColumnCount));
        if( ! NumberUtils.isNumber(lastCellFirstRow) ) {
          hasHeaderRow = true;

          // Set the columns header caption in mapping, it is kept as fileCaption, as caption becomes the one of the mapped BindingItem, see UploadMapping
          for(int bi = 0; bi < importColumnCount; bi++) {
            String header = frRs.getString(frSqlEngine.getIndex("col_"+(bi+1)));
            uc.setMappingBindingItemAttribute(bi, "caption", header == null ? "" : header);
            uc.setMappingBindingItemAttribute(bi, UploadMapping.ATTR_FILE_CAPTION, header == null ? "" : header);
          }
        }
      }
      uc.setHasHeaderRow(hasHeaderRow);
    } finally {
      Closer.closeAllSQLObjects(frRs, frPs);
    }

    try {
      // Data distinctness and isDim in mapping
      // If it is already given, we will not touch it though
      boolean dimIsAlreadySet = false;
      for(int b = 0; ! dimIsAlreadySet && b < importColumnCount; b++) {
        dimIsAlreadySet = uc.getMappingBindingItemAttribute(b, "isDim") != null
                          || uc.getMappingBindingItemAttribute(b, "dimId") != null;
      }
      SQLEngine cdSqlEngine = new SQLEngine();
      String transCdSelectSql = cdSqlEngine.transform(getSelectCntDistinctSql(importColumnCount));
      cdPs = con.prepareStatement(transCdSelectSql);
      cdPs.setString(1, uploadId);
      cdRs = cdPs.executeQuery();
      if(cdRs.next()) {
        // Update the columns header caption in mapping
        int rowsCnt = cdRs.getInt(1);
        for(int bi = 0; bi < importColumnCount; bi++) {
          int cntDist = cdRs.getInt(cdSqlEngine.getIndex("col_"+(bi+1)));
          float distRat = (float)cntDist / rowsCnt;
          int cntNonNumeric = cdRs.getInt(cdSqlEngine.getIndex("col_"+(bi+1)) + 2);
          float isNumRat = 1f - (float)cntNonNumeric / rowsCnt;
          uc.setMappingBindingItemAttribute(bi, "distinctRatio", Float.toString(distRat));
          uc.setMappingBindingItemAttribute(bi, "isNumRatio", Float.toString(isNumRat));
          // Treat this an all preceding columns as dim, unless that is already set
          if( bi < importColumnCount - 1
              && (distRat < DIST_THRESHOLD || isNumRat < ISNUM_THRESHOLD)
              && ! dimIsAlreadySet ) {
            for(int revBi = bi + 1; revBi >= 0; revBi--)
              uc.setMappingBindingItemAttribute(revBi, "isDim", "true");
          }
        }
      }

      // Guess the target BindingSet, a column of the file matches a BindingItem if its header equals the BindingItem's id or caption, see UploadMapping.
      // A single given target was chosen by the user, it is always taken, even if no or not all mandatory columns match, the user can complete the mapping (BCD_UPLOAD_MAPPING).
      // If a list of candidates is given, the one with clearly the most matching columns is taken. A candidate missing a mandatory column is dropped.
      // If several candidates share the most matches, the target is ambiguous and none is taken, the step result lists the candidates, so the client can let the user choose
      String bestMatchId = null;
      int bestMatchCnt = 0;
      boolean ambiguous = false;
      StringBuilder candidates = new StringBuilder();
      // The values the server writes, a project may have its own rules, see UploadServerValues
      UploadServerValues serverValues = UploadServerValues.forUpload(uc, userId);
      for(String targetBsId: allowedTargetBs) {
        StandardBindingSet targetBs = Bindings.getInstance().get(targetBsId, null);
        // Columns the server always writes are not mapped, those it fills if not mapped, like a tenant, do not need a column of the file
        int matches = UploadMapping.countHeaderMatches(uc, targetBs, serverValues.getServerOnlyBRefs(targetBs));
        if(allowedTargetBs.size() == 1) {
          bestMatchId = targetBsId;
          bestMatchCnt = matches;
          continue;
        }
        if(matches == 0 || UploadMapping.hasMandatoryWithoutHeader(uc, targetBs, serverValues.getFillableBRefs(targetBs)))
          continue;
        candidates.append(candidates.length() > 0 ? "," : "").append(targetBsId).append(":").append(matches);
        // For this BindingSet we found more matching BindingItems than before and also all mandatory fields could be matched -> best assumption so far
        if(matches > bestMatchCnt) {
          bestMatchCnt = matches;
          bestMatchId = targetBsId;
          ambiguous = false;
        } else if(matches == bestMatchCnt) {
          ambiguous = true;
        }
      }
      if(ambiguous)
        bestMatchId = null;
      uc.setTargetBs(bestMatchId);

      // Map the columns with a matching header, the others are not written. For a file without header row, by position.
      // It is a proposal, the user can change it with BCD_UPLOAD_MAPPING
      List<String> missingColumns = new ArrayList<>();
      Set<String> serverSet = new HashSet<>();
      if(bestMatchId != null) {
        StandardBindingSet targetBs = Bindings.getInstance().get(bestMatchId, null);
        bestMatchCnt = UploadMapping.mapProposal(uc, targetBs, serverValues.getServerOnlyBRefs(targetBs));
        // Columns the server fills if not mapped do not need a column of the file, they are listed for the client in serverSetColumns
        serverSet = serverValues.getFillableBRefs(targetBs);
        missingColumns = UploadMapping.getMissingColumns(uc, targetBs, serverSet);
      }

      // Response
      // No target (none of several candidates matches) is an error, which also stops the following steps of the request, the user needs to choose one.
      // An ambiguous target, no matching column or missing mandatory columns (listed in missingColumns) are a warning, the user can choose or complete the mapping
      ReturnCode rc = ambiguous || bestMatchId != null && (bestMatchCnt == 0 || ! missingColumns.isEmpty()) ? ReturnCode.WARN
                    : bestMatchId == null ? ReturnCode.ERROR : ReturnCode.OK;
      uc.addStepResult(STEP_ID, rc, new JsonLiteral().set("targetBs", bestMatchId).set("columnCount", bestMatchCnt)
          .set("ambiguous", ambiguous ? "true" : "false").set("candidates", candidates.toString())
          .set("missingColumns", String.join(", ", missingColumns)).set("serverSetColumns", String.join(",", serverSet)).toJSONString());
    } catch(UnsupportedOperationException ex) {
      // A write callback of a target declares BindingItems it sets but cannot provide their values for an upload
      uc.addStepResult(STEP_ID, ReturnCode.ERROR, new JsonLiteral().set("error", ex.getMessage()).toJSONString());
    } catch(BindingException ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    } finally {
      Closer.closeAllSQLObjects(cdRs, cdPs);
    }
    
  }

  /**
   * Helper returning a SELET for reading the imported columns of the first row
   * @param numCataCols
   * @return
   */
  private String getSelectFirstRowSql(final int numCataCols) {
    StringBuilder sql = new StringBuilder();
    sql.append("#set( $k = $bindings.bcd_dataupload_rowcol ) ");
    sql.append(" SELECT ");
    String sep = "";
    for(int c = 1; c <= numCataCols; c++ ) {
      sql.append(sep);
      sql.append("$k.col_").append(c);
      sep = ", ";
    }
    sql.append(" FROM $k.getTableReference()");
    sql.append(" WHERE $k.uploadId = ?  AND $k.rowNumber = (select min($k.rowNumber) from $k.getTableReference() WHERE $k.uploadId = ?)");
    return sql.toString();
  }

  /**
   * Helper returning a SELET for reading the distinct values vs total values
   * @param numCataCols
   * @return
   */
  private String getSelectCntDistinctSql(final int numCataCols) {
    StringBuilder sql = new StringBuilder();
    sql.append("#set( $k = $bindings.bcd_dataupload_rowcol ) ");
    sql.append(" SELECT count(*) ");
    for(int c = 1; c <= numCataCols; c++ ) {
      sql.append(", count(distinct($k.col_").append(c).append("))");
      sql.append(", count(LENGTH(TRIM(TRANSLATE($k.col_").append(c).append(", ' +-.0123456789', ' '))) )");
    }
    sql.append(" FROM $k.getTableReference()");
    sql.append(" WHERE $k.uploadId = ?");
    return sql.toString();
  }
}
