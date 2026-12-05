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
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.BindingSet;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.sqlengine.SQLEngine;
import de.businesscode.util.jdbc.Closer;


/**
 * Base class for inserting a file available as BLOB column- and cell wise to bcd_dataupload_rowcol
 * <p>
 * The BindingItem {@value #FORMULA_COLS_BI} of bcd_dataupload_rowcol receives per row the comma separated
 * column numbers (1-based, matching col_n) of cells holding an Excel formula, for example "5,6,9", or NULL if there are none.
 * The cells themselves hold the formula's cached result.
 * The number of formula cells of the upload is set to bcd_dataupload_control.formulaCells as a summary.
 * <p>
 * Rows without any value are skipped, row_number still matches the row in the file (Excel row, CSV line), so it can have gaps.
 * Empty cells at the end of a row are dropped, so they do not count for the number of columns needed in bcd_dataupload_rowcol.
 */
public class UploadToRowCol implements IUploadStep, IUploadToRowColCallback
{
  public static String STEP_ID = "BCD_UPLOAD_TO_ROWCOL";

  private static final Logger log = LogManager.getLogger(UploadToRowCol.class);

  public static final int NON_DATA_COLUMNS = 2; // uploadId and rowNumber, formulaCols is handled separately

  /** BindingItem of bcd_dataupload_rowcol holding the column numbers of formula cells, see class description */
  public static final String FORMULA_COLS_BI = "formulaCols";

  protected final UploadControl uc;
  protected final String uploadId;
  protected final String userId;

  private final int BATCH_SIZE = 500;
  private boolean isExecuted = false;
  private int rowNumber = 1;
  private PreparedStatement insertPs = null; 
  private int targetCols = 0;
  private final List<String> rowData = new ArrayList<>();
  private final StringBuilder rowFormulaCols = new StringBuilder();
  private int rowFormulaCellCount = 0;
  private int rowLastFormulaCol = 0; // 1-based, 0 if the row has no formula
  private int formulaCellCount = 0;
  private final IUploadToRowColParser uploadToRowColImpl;

  /**
   * Open the file with the given uploaId, split it into columns and write it to bcd_dataupload_staging
   * We remove any previous data for uploadId from bcd_dataupload_rowcol
   * @param uc UploadControl
   */
  public UploadToRowCol(UploadControl uc, String userId) throws Exception {
    
    this.uploadId = uc.getUploadId();
    this.userId = userId;
    this.uc = uc;

    // Are we going for Excel or CSV parsing?
    String fileName = uc.getSourceName();
    if( fileName.toLowerCase().endsWith(".xlsx") || fileName.toLowerCase().endsWith(".xls") ) {
      uploadToRowColImpl = new UploadToRowColExcel(uc, this);
    } else {
      uploadToRowColImpl = new UploadToRowColCsv(uc, this);
    }
  }

  /**
   * Parse the file in blob an load it cell-wise to bcd_dataupload_rowcol
   * @throws Exception
   */
  @Override
  public void process() throws UploadException, SQLException {
    Connection con = UploadControl.getManagedUploadConnection(STEP_ID);

    // First delete all rows from rowcol table from previous attempts
    try(PreparedStatement deletePs = con.prepareStatement(new SQLEngine().transform(deleteRowColSql)); ) {
      deletePs.setString(1, uploadId);
      deletePs.executeUpdate();
    }

    // Parse the input and fill bcd_dataupload_rowcol
    try {
      uploadToRowColImpl.process();
    } catch(Exception ex) {
      // Database issues are server errors. Parsers may only throw RuntimeExceptions from their callbacks, so the SQLException can be a cause
      for(Throwable t = ex; t != null; t = t.getCause()) {
        if(t instanceof SQLException)
          throw new UploadException(STEP_ID, UploadException.Reason.FAILED_FILL_ROWCOL, ex);
      }
      // Otherwise the file could not be read, like a broken file or HTML saved as .xls. That is an issue of the file, not of the server:
      // The step ends with ERROR, which also stops the following steps of the request, see UploadServlet
      log.warn("Upload " + uploadId + ": file '" + uc.getSourceName() + "' could not be read: " + ex.getMessage());
      uc.addStepResult(STEP_ID, UploadControl.ReturnCode.ERROR, new JsonLiteral().set("error", "The file could not be read")
          .set("detail", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()).toJSONString());
      return;
    }

    // Update upload control
    uc.setImportColumnCount(targetCols - NON_DATA_COLUMNS);
    uc.setImportRowCount(rowNumber - 1);
    uc.setFormulaCellCount(formulaCellCount);

    // Add add a step
    uc.addStepResult(STEP_ID, UploadControl.ReturnCode.OK, new JsonLiteral().set("rows", rowNumber-1).set("columns", targetCols).set("formulaCells", formulaCellCount).toJSONString());
  }

  /**
   * Expects consecutive cells, null is allowed for value
   * @param value
   * @throws SQLException
   */
  @Override
  public void nextCell(String value) throws SQLException {
    nextCell(value, false);
  }

  /**
   * Expects consecutive cells, null is allowed for value
   * @param value
   * @param isFormula true if the cell holds a formula, value is then its cached result
   * @throws SQLException
   */
  @Override
  public void nextCell(String value, boolean isFormula) throws SQLException {
    rowData.add(value);
    if (isFormula) {
      rowFormulaCols.append(rowFormulaCols.length() > 0 ? "," : "").append(rowData.size());
      rowFormulaCellCount++;
      rowLastFormulaCol = rowData.size();
    }
  }

  /**
   * Starts a new line
   * @throws SQLException
   */
  @Override
  public void startLine() throws SQLException {
    rowData.clear();
    rowFormulaCols.setLength(0);
    rowFormulaCellCount = 0;
    rowLastFormulaCol = 0;
  }

  /**
   * Ends a line, adds possible missing trailing cells
   * @throws Exception
   */
  @Override
  public void endLine() throws Exception {

    // Rows without any value, like gaps or formatted but empty rows below the data, are not written.
    // The row number still counts them, so it keeps matching the row in the file (Excel row, CSV line)
    if (rowData.stream().allMatch(v -> v == null || v.trim().isEmpty())) {
      rowNumber++;
      return;
    }
    formulaCellCount += rowFormulaCellCount;

    // Trailing empty cells, like trailing separators in CSV or a stray blank far right in Excel, do not count for the width of the upload.
    // Formula cells are kept, even with an empty result, so that formulaCols stays consistent
    while (rowData.size() > rowLastFormulaCol) {
      String last = rowData.get(rowData.size() - 1);
      if (last != null && !last.trim().isEmpty())
        break;
      rowData.remove(rowData.size() - 1);
    }

    // If the statement is too short (does not hold enough data columns),
    // execute it so far and get a longer one
    getInsertStmt(rowData.size());

    // Set the values for the cells
    int cellIndex = 1;
    insertPs.setString(cellIndex++, uploadId);
    insertPs.setInt(cellIndex++, rowNumber);
    if (rowFormulaCols.length() == 0)
      insertPs.setNull(cellIndex++, Types.VARCHAR);
    else
      insertPs.setString(cellIndex++, rowFormulaCols.toString());
    for( String value: rowData ) {
      if(value == null) {
        insertPs.setNull(cellIndex++, Types.VARCHAR);
      } else {
        insertPs.setString(cellIndex++, value);
      }
    }

    // Append possible missing trailing cells
    while(cellIndex <= targetCols + 1) { // + 1 for formulaCols
      insertPs.setNull(cellIndex++, Types.VARCHAR);
    }

    insertPs.addBatch();
    
    // Execute batch every BATCH_SIZE rows
    if (rowNumber % BATCH_SIZE == 0) {
      insertPs.executeBatch();
      isExecuted = true;
    } else
      isExecuted = false;

    // Prepare next row
    rowNumber++;
  }

  /**
   * Data fully parsed
   * @throws SQLException
   */
  @Override
  public void endFile() throws Exception  {

    // Write the last bulk set
    if (insertPs != null && ! isExecuted) {
      insertPs.executeBatch();
    }
    Closer.closeAllSQLObjects( insertPs );
  }

  /**
   * Get a PreparedStatement for the required number of data cells
   * If there is already one, make sure its data is written back, we assume there is always a line finished here
   * @param dataCols
   * @throws Exception
   */
  private void getInsertStmt(int dataCols) throws Exception {

    // Maybe the statement exists already and is working with enough columns
    if(insertPs != null && rowData.size() <= targetCols - NON_DATA_COLUMNS) {
      return;
    }

    // Otherwise close the current one (if any)
    if(insertPs != null) {
      insertPs.executeBatch();
      insertPs.close();
    }
    
    // Get a Statement with enough columns
    StandardBindingSet rowColBs = Bindings.getInstance().get("bcd_dataupload_rowcol", null);
    Collection<BindingItem> bItems = rowColBs.getBindingItems();
    StringBuilder insertStmtSb = new StringBuilder(insertRowColSqlFragment);
    StringBuilder insertStmtSbHv = new StringBuilder("(?, ?, ?");
    targetCols = NON_DATA_COLUMNS;
    for(BindingItem bItem: bItems) {
      if( bItem.getId().startsWith("col_") ) {
        insertStmtSb.append(", ").append(bItem.getColumnExpression());
        insertStmtSbHv.append(", ?");
        targetCols++;
      }
      if(targetCols == dataCols + NON_DATA_COLUMNS)
        break;
    }

    // Does rowcol hold enough columns?
    if(targetCols < dataCols + NON_DATA_COLUMNS)
      throw new UploadException(STEP_ID, UploadException.Reason.TOO_MANY_COLUMNS);

    String insertStatement = insertStmtSb.append(") VALUES ").append(insertStmtSbHv.toString()).append(")").toString();
    Connection con = UploadControl.getManagedUploadConnection(STEP_ID);
    insertPs = con.prepareStatement(new SQLEngine().transform(insertStatement));
  }
  
  private static final String deleteRowColSql =
      "#set( $k = $bindings.bcd_dataupload_rowcol ) "+
      "DELETE FROM $k WHERE $k.uploadId = ? ";

  // dont use aliases for INSERTs ( PostgreSQL )
  private static final String insertRowColSqlFragment =
      "#set( $k = $bindings.bcd_dataupload_rowcol ) "+
      "INSERT INTO $k.plainTableName ($k.uploadId_, $k.rowNumber_, $k.formulaCols_";

}


/**
 * Parsing a file and writing it back into bcd_dataupload_rowcol, possibly with help of IUploadToRowColCallback
 */
interface IUploadToRowColParser {
  public void process() throws Exception;
}


/**
 * Writing cell by cell into bcd_dataupload_rowcol
 */
interface IUploadToRowColCallback {
  /**
   * Starts a new line
   * @throws SQLException
   */
  void startLine() throws SQLException;

  /**
   * Ends a line, adds possible missing trailing cells
   * @throws Exception
   */
  void endLine() throws Exception;

  /**
   * Data fully parsed
   * @throws SQLException
   */
  void endFile() throws Exception;

  /**
   * Expects consecutive cells, null is allowed for value
   * @param value
   * @throws SQLException
   */
  void nextCell(String value) throws SQLException;

  /**
   * Expects consecutive cells, null is allowed for value
   * @param value
   * @param isFormula true if the cell holds a formula, value is then its cached result
   * @throws SQLException
   */
  void nextCell(String value, boolean isFormula) throws SQLException;
}
