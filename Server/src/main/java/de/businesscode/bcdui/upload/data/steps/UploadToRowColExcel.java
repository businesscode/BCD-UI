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

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import javax.xml.parsers.ParserConfigurationException;

import org.apache.poi.openxml4j.exceptions.OpenXML4JException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.ooxml.util.SAXHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler.SheetContentsHandler;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;

import de.businesscode.bcdui.toolbox.Configuration;
import de.businesscode.bcdui.upload.data.UploadControl;

/**
 * Responsible to read an Excel xlsx or xls file from a BLOB and write it row and cell to bcd_dataupload_rowcol
 * <p>
 * How numeric cells (including the cached results of formula cells) are written is controlled by the boolean configuration
 * parameter {@value #CONFIG_EXCEL_IMPORT_WITH_DISPLAY_FORMAT}, which can be set in context.xml, web.xml or in bcd_db_properties (scope 'server'):
 * <ul>
 *   <li>false (default): the full precision value without thousands separator, for example "77652.895".
 *       Percent cells deliver the factor ("0.5" instead of "50%").
 *       Dates are written as {@value #DATE_FORMAT} or, if they have a time part, as {@value #DATE_TIME_FORMAT}.</li>
 *   <li>true (behavior before BCD-UI 6.0.2): the value as displayed by the cell's number format in English locale,
 *       for example "77,653" for 77652.895 with format "#,##0". Dates are written as {@value #DATE_FORMAT}, a time part is lost.</li>
 * </ul>
 * Text, boolean and error cells are not affected.
 */
public class UploadToRowColExcel implements IUploadToRowColParser, SheetContentsHandler {

  public static final String DATE_FORMAT        = "yyyy-MM-dd";
  public static final String DATE_TIME_FORMAT   = "yyyy-MM-dd HH:mm:ss";
  public static final char EXCEL_CSV_DELIMITER  = ';';
  public static final Locale DATA_FORMAT_LOCALE = Locale.ENGLISH;

  /** Boolean configuration parameter, if true numeric Excel values are written in their display format, default false, see class description */
  public static final String CONFIG_EXCEL_IMPORT_WITH_DISPLAY_FORMAT = "bcdui/upload/excelImportWithDisplayFormat";

  private static final DateTimeFormatter DATE_FORMATTER      = DateTimeFormatter.ofPattern(DATE_FORMAT);
  private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern(DATE_TIME_FORMAT);

  private int currentRow = -1;
  private int currentCol = -1;
  private String startCell = null;
  private String endCell = null;
  /** True while the xlsx parser is inside a cell having a formula element, see {@link #processSheet} */
  private boolean currentCellIsFormula = false;

  protected final UploadControl uc;
  protected final UploadToRowCol uploadToRowCol;
  protected final boolean rawValues;

  /**
   * Constructor
   * @param uc
   * @param uploadToRowCol
   * @throws Exception
   */
  public UploadToRowColExcel(UploadControl uc, UploadToRowCol uploadToRowCol) throws Exception {
    this.uc = uc;
    this.uploadToRowCol = uploadToRowCol;
    this.rawValues = isRawValuesConfigured();
    uc.setDelimiter(EXCEL_CSV_DELIMITER);
  }

  /**
   * @return false if {@value #CONFIG_EXCEL_IMPORT_WITH_DISPLAY_FORMAT} is set to true (as Boolean or String),
   *         true (full precision values) if it is false, not set or cannot be read
   */
  protected static boolean isRawValuesConfigured() {
    try {
      Object value = Configuration.getInstance().getConfigurationParameter(CONFIG_EXCEL_IMPORT_WITH_DISPLAY_FORMAT, Boolean.FALSE);
      return value == null || !Boolean.parseBoolean(value.toString().trim());
    } catch (Exception e) {
      return true;
    }
  }

  /**
   * Writes a numeric Excel value without applying its display format
   * @param value             The numeric value as stored in the Excel file
   * @param formatIndex       Index of the cell's number format, used to detect dates
   * @param formatString      The cell's number format, used to detect dates
   * @param use1904Windowing  True if the workbook uses the 1904 date system
   * @return Dates as {@value #DATE_FORMAT}, or {@value #DATE_TIME_FORMAT} if they have a time part, numbers in full precision without exponent or thousands separator
   */
  static String formatRawValue(double value, int formatIndex, String formatString, boolean use1904Windowing) {
    if (formatString != null && DateUtil.isADateFormat(formatIndex, formatString) && DateUtil.isValidExcelDate(value)) {
      LocalDateTime dateTime = DateUtil.getLocalDateTime(value, use1904Windowing, true);
      return dateTime.toLocalTime().equals(LocalTime.MIDNIGHT) ? dateTime.format(DATE_FORMATTER) : dateTime.format(DATE_TIME_FORMATTER);
    }
    if (Double.isNaN(value) || Double.isInfinite(value))
      return String.valueOf(value);
    // BigDecimal.valueOf uses the shortest representation of the double (0.157 stays 0.157), stripTrailingZeros turns 17584.0 into 17584
    BigDecimal bd = BigDecimal.valueOf(value).stripTrailingZeros();
    return bd.signum() == 0 ? "0" : bd.toPlainString();
  }

  /**
   * Open the file with the given uploadId, split it into rows and cells and write it to bcd_dataupload_staging
   */
  public void process() throws Exception {
    try {
      if (uc.getSourceName().toLowerCase().endsWith(".xlsx")) { // XSSF
        try (OPCPackage p = OPCPackage.open(uc.getFileBlobIs())) {
          process(p);
        }
      } else { // HSSF
        try (InputStream is = uc.getFileBlobIs()) {
          // create a new org.apache.poi.poifs.filesystem.Filesystem
          try (POIFSFileSystem poifs = new POIFSFileSystem(is)) {
            process(poifs);
          }
        }
      }
    } finally {
      uc.setDateFormat(DATE_FORMAT);
      uc.setSheetRange(startCell + ":" + endCell);
      uploadToRowCol.endFile();
    }
  }


  /**
   * Excel file does not include empty rows but they are detected by their row number
   * @param number
   * @throws Exception
   */
  private void outputMissingRows(int number) throws Exception {
    for (int i=0; i<number; i++) {
      uploadToRowCol.startLine();
      uploadToRowCol.endLine();
    }
  }

  /**
   * New Row
   */
  @Override
  public void startRow(int rowNum) throws RuntimeException {
    try {
      // If there were gaps, output the missing rows
      outputMissingRows(rowNum-currentRow-1);
      // Prepare for this row
      currentRow = rowNum;
      currentCol = -1;
      uploadToRowCol.startLine();
    } catch (Exception e) {
      // SheetContentsHandler does only allow RuntimeException
      throw new RuntimeException(e);
    }
  }

  /**
   * Callback for row finish
   */
  @Override
  public void endRow(int rowNum) throws RuntimeException {
    try {
      uploadToRowCol.endLine();
    } catch (Exception e) {
      // SheetContentsHandler does only allow RuntimeException
      throw new RuntimeException(e);
    }
  }

  /**
   * Callback for a detected cell
   * Skipped cells will be added, 
   */
  @Override
  public void cell(String cellReference, String formattedValue, XSSFComment comment) throws RuntimeException {

    // Gracefully handle missing CellRef here in a similar way as XSSFCell does
    if(cellReference == null) {
      cellReference = new CellAddress(currentRow, currentCol).formatAsString();
    }
    // TODO Set startCell and endCell correct even if first/last cell is not filled
    if(startCell == null ) {
      startCell = cellReference;
    }
    endCell = cellReference;

    // Did we miss any cells?
    int thisCol = (new CellReference(cellReference)).getCol();
    int missedCols = thisCol - currentCol - 1;
    try {
      for (int i=0; i<missedCols; i++) {
        uploadToRowCol.nextCell(null);
      }
      currentCol = thisCol;
      uploadToRowCol.nextCell(formattedValue, currentCellIsFormula);
    } catch (SQLException e) {
      // We can only throw a RuntimeException here because SheetContentsHandler does not allow full Exceptions
      throw new RuntimeException(e);
    }
  }

  @Override
  public void headerFooter(String text, boolean isHeader, String tagName) {
  }

  /**
   * processes XLS Workbook
   * 
   * @param poifs
   * @throws IOException
   */
  private void process(POIFSFileSystem poifs) throws IOException {
    new Xls2RowCol(poifs, -1, uc.getSheetName(), rawValues) {
      @Override
      void endRow(int rowIdx) {
        UploadToRowColExcel.this.endRow(rowIdx);
      }

      @Override
      void startRow(int rowIdx) {
        UploadToRowColExcel.this.startRow(rowIdx);
      }

      @Override
      void nextCell(String value) {
        nextCell(value, false);
      }

      @Override
      void nextCell(String value, boolean isFormula) {
        try {
          uploadToRowCol.nextCell(value, isFormula);
        } catch (SQLException e) {
          throw new RuntimeException(e);
        }
      }

    }.process();
  }

  /**
   * Processes whole workbook, currently only the first sheet is read
   * @param xlsxPackage
   * @throws IOException
   * @throws OpenXML4JException
   * @throws SAXException
   */
  public void process(OPCPackage xlsxPackage) throws IOException, OpenXML4JException, SAXException, ParserConfigurationException {
    ReadOnlySharedStringsTable strings = new ReadOnlySharedStringsTable(xlsxPackage);
    XSSFReader xssfReader = new XSSFReader(xlsxPackage);
    StylesTable styles = xssfReader.getStylesTable();
    XSSFReader.SheetIterator iter = (XSSFReader.SheetIterator) xssfReader.getSheetsData();
    while (iter.hasNext()) {
      // TODO allow to set a sheet per user
      InputStream stream = iter.next();

      // If a sheet name is given just import that one
      if(uc.getSheetName() != null) {
        if(uc.getSheetName().equals(iter.getSheetName())) {
          processSheet(styles, strings, this, stream);
          stream.close();
          break;
        }
      }
      // Otherwise the very first one
      // TODO select sheet with most data instead of the first one
      else {
        uc.setSheetName(iter.getSheetName());
        processSheet(styles, strings, this, stream);
        stream.close();
        break;
      }
    }
  }

  /**
   * Process a single sheet. Currently all data of the sheet is read
   * TODO handle merged cells
   * @param styles
   * @param strings
   * @param sheetHandler
   * @param sheetInputStream
   * @throws IOException
   * @throws SAXException
   */
  public void processSheet( StylesTable styles, ReadOnlySharedStringsTable strings, SheetContentsHandler sheetHandler, InputStream sheetInputStream) 
      throws IOException, SAXException, ParserConfigurationException {
    
    /**
     * We convert all Excel dates into ISO format and output data in english format
     * In raw mode, numbers are written in full precision instead of their display format, see class description
     */
    DataFormatter formatter = rawValues ? new DataFormatter(Locale.ENGLISH) {
      @Override
      public String formatRawCellContents(double value, int formatIndex, String formatString, boolean use1904Windowing) {
        return formatRawValue(value, formatIndex, formatString, use1904Windowing);
      }
    } : new DataFormatter(Locale.ENGLISH) {
      /**
       * Our data formatter does always write DATE_FORMAT
       * TODO Date+Time information
       */
      @Override
      public String formatRawCellContents(double value, int formatIndex, String formatString, boolean use1904Windowing) {
        if( DateUtil.isADateFormat(formatIndex,formatString) )
          formatString = DATE_FORMAT;
        return super.formatRawCellContents(value, formatIndex, formatString, use1904Windowing);
      }
    };

    /**
     * Parse the file and output with the help of sheetHandler (which is this)
     * SheetContentsHandler does not tell whether a cell is a formula, so we watch for the formula element &lt;f&gt;,
     * which comes before the cell's value &lt;v&gt; and thus before the cell() callback
     */
    InputSource sheetSource = new InputSource(sheetInputStream);
    XMLReader sheetParser = XMLHelper.newXMLReader();
    ContentHandler handler = new XSSFSheetXMLHandler( styles, null, strings, sheetHandler, formatter, false) {
      @Override
      public void startElement(String uri, String localName, String qName, Attributes attributes) throws SAXException {
        if ("c".equals(localName))
          currentCellIsFormula = false;
        else if ("f".equals(localName))
          currentCellIsFormula = true;
        super.startElement(uri, localName, qName, attributes);
      }
    };
    sheetParser.setContentHandler(handler);
    sheetParser.parse(sheetSource);
  }
}
