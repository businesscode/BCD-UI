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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.upload.data.UploadControl;

/**
 * Helpers for the column mapping of an upload, stored in bcd_dataupload_control.mapping with one bnd:C per column of the file,
 * its id is the target BindingItem, empty if the column is not written. Used by BCD_UPLOAD_HEURISTIC.
 * <p>
 * A column of the file matches a BindingItem if its header equals the BindingItem's id or caption, ignoring case, blanks and underscores.
 * The mapping attribute {@value #ATTR_FILE_CAPTION} keeps the header of the column in the file, as caption is overwritten with the one of the mapped BindingItem
 */
public class UploadMapping {

  /** Mapping attribute holding the header of the column in the file */
  public static final String ATTR_FILE_CAPTION = "fileCaption";

  private UploadMapping() {
  }

  /**
   * @param bi
   * @return true if the BindingItem can receive a column of the file: not filled by the upload itself (bcd_uploadId, bcd_rowNumber) and not read-only
   */
  public static boolean isMappable(BindingItem bi) {
    return bi != null && ! Upload2TargetBs.isReservedBindingItem(bi.getId()) && ! bi.isReadOnly();
  }

  /**
   * @param bi
   * @return true if the BindingItem needs a value: key or not nullable
   */
  public static boolean isMandatory(BindingItem bi) {
    return bi.isKey() || bi.getJDBCNullable() != null && bi.getJDBCNullable() != 1;
  }

  /**
   * @param uc
   * @param col 0-based column of the file
   * @return the header of the column in the file, empty if there is none
   */
  public static String getFileCaption(UploadControl uc, int col) {
    String fileCaption = uc.getMappingBindingItemAttribute(col, ATTR_FILE_CAPTION);
    return fileCaption.isEmpty() ? uc.getMappingBindingItemAttribute(col, Bindings.captionAttribute) : fileCaption;
  }

  /**
   * A column header matches a BindingItem if it equals its id or caption, ignoring case, blanks and underscores. An empty header matches nothing
   * @param bi
   * @param header
   * @return true if matching
   */
  public static boolean headerMatches(BindingItem bi, String header) {
    String normHeader = normalize(header);
    if(normHeader.isEmpty())
      return false;
    String normCaption = normalize(bi.getAttribute(Bindings.captionAttribute, ""));
    return normalize(bi.getId()).equals(normHeader) || normCaption.equals(normHeader);
  }

  private static String normalize(String s) {
    return s == null ? "" : s.toLowerCase().replace("_", "").replace(" ", "");
  }

  /**
   * @param uc
   * @param targetBs
   * @return number of columns of the file whose header matches a mappable BindingItem of the target
   */
  public static int countHeaderMatches(UploadControl uc, StandardBindingSet targetBs) {
    int matches = 0;
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(! isMappable(bi))
        continue;
      for(int col = 0; col < uc.getImportColumnCount(); col++) {
        if(headerMatches(bi, getFileCaption(uc, col))) {
          matches++;
          break;
        }
      }
    }
    return matches;
  }

  /**
   * @param uc
   * @param targetBs
   * @return true if a mandatory mappable BindingItem of the target has no column of the file with a matching header
   */
  public static boolean hasMandatoryWithoutHeader(UploadControl uc, StandardBindingSet targetBs) {
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(! isMappable(bi) || ! isMandatory(bi))
        continue;
      boolean found = false;
      for(int col = 0; col < uc.getImportColumnCount() && ! found; col++)
        found = headerMatches(bi, getFileCaption(uc, col));
      if(! found)
        return true;
    }
    return false;
  }

  /**
   * Proposes a mapping for the target: by header, or for a file without header row, by position
   * @param uc
   * @param targetBs
   * @return number of mapped columns
   */
  public static int mapProposal(UploadControl uc, StandardBindingSet targetBs) {
    return uc.hasHeaderRow() != null && ! uc.hasHeaderRow() ? mapByPosition(uc, targetBs) : mapByHeader(uc, targetBs);
  }

  /**
   * Maps the columns of the file in their order to the mappable BindingItems of the target in theirs, for a file without header row.
   * If the file has more columns than the target, the remaining ones are not written
   * @param uc
   * @param targetBs
   * @return number of mapped columns
   */
  public static int mapByPosition(UploadControl uc, StandardBindingSet targetBs) {
    List<BindingItem> mappable = new ArrayList<>();
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(isMappable(bi))
        mappable.add(bi);
    }
    int mapped = 0;
    for(int col = 0; col < uc.getImportColumnCount(); col++) {
      if(col < mappable.size()) {
        setMapping(uc, col, mappable.get(col));
        mapped++;
      } else
        clearMapping(uc, col);
    }
    return mapped;
  }

  /**
   * Maps each column of the file whose header matches a mappable BindingItem of the target, the other columns are not written.
   * A BindingItem is only mapped once, to the first matching column
   * @param uc
   * @param targetBs
   * @return number of mapped columns
   */
  public static int mapByHeader(UploadControl uc, StandardBindingSet targetBs) {
    int mapped = 0;
    Set<String> used = new HashSet<>();
    for(int col = 0; col < uc.getImportColumnCount(); col++) {
      clearMapping(uc, col);
      for(BindingItem bi: targetBs.getBindingItems()) {
        if(isMappable(bi) && ! used.contains(bi.getId()) && headerMatches(bi, getFileCaption(uc, col))) {
          setMapping(uc, col, bi);
          used.add(bi.getId());
          mapped++;
          break;
        }
      }
    }
    return mapped;
  }

  /**
   * Maps a column of the file to a BindingItem, taking over the information needed for validation and writing
   * @param uc
   * @param col 0-based column of the file
   * @param bi
   */
  public static void setMapping(UploadControl uc, int col, BindingItem bi) {
    rememberFileCaption(uc, col);
    uc.setMappingBindingItemAttribute(col, "id", bi.getId());
    uc.setMappingBindingItemAttribute(col, Bindings.captionAttribute, bi.getAttribute(Bindings.captionAttribute, ""));
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcDataTypeNameAttribute, bi.getJDBCDataTypeName());
    uc.setMappingBindingItemAttribute(col, Bindings.keyAttributeName, bi.isKey() ? "1" : "0");
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcNullableAttribute, String.valueOf(bi.getJDBCNullable()));
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcColumnDisplaySizeAttribute, String.valueOf(bi.getJDBCColumnDisplaySize()));
  }

  /**
   * The column of the file is not written, its caption is the header of the file again
   * @param uc
   * @param col 0-based column of the file
   */
  public static void clearMapping(UploadControl uc, int col) {
    rememberFileCaption(uc, col);
    uc.setMappingBindingItemAttribute(col, "id", "");
    uc.setMappingBindingItemAttribute(col, Bindings.captionAttribute, uc.getMappingBindingItemAttribute(col, ATTR_FILE_CAPTION));
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcDataTypeNameAttribute, "");
    uc.setMappingBindingItemAttribute(col, Bindings.keyAttributeName, "");
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcNullableAttribute, "");
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcColumnDisplaySizeAttribute, "");
  }

  /** Before caption is overwritten the first time, it holds the header of the file */
  private static void rememberFileCaption(UploadControl uc, int col) {
    if(uc.getMappingBindingItemAttribute(col, ATTR_FILE_CAPTION).isEmpty())
      uc.setMappingBindingItemAttribute(col, ATTR_FILE_CAPTION, uc.getMappingBindingItemAttribute(col, Bindings.captionAttribute));
  }

  /**
   * @param uc
   * @param targetBs
   * @param filledBRefs BindingItems which get their value otherwise, like from the server
   * @return captions (or ids) of the mandatory mappable BindingItems of the target, which have no column of the file and are not in filledBRefs
   */
  public static List<String> getMissingColumns(UploadControl uc, StandardBindingSet targetBs, Collection<String> filledBRefs) {
    Set<String> mapped = new HashSet<>();
    for(int col = 0; col < uc.getImportColumnCount(); col++)
      mapped.add(uc.getMappingBindingItemAttribute(col, "id"));
    List<String> missing = new ArrayList<>();
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(isMappable(bi) && isMandatory(bi) && ! mapped.contains(bi.getId()) && ! filledBRefs.contains(bi.getId()))
        missing.add(bi.getAttribute(Bindings.captionAttribute, bi.getId()));
    }
    return missing;
  }
}
