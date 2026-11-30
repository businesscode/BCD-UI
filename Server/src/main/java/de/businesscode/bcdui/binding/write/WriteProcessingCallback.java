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
package de.businesscode.bcdui.binding.write;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.BindingSet;
import de.businesscode.bcdui.wrs.save.ServerSideValueBean;

abstract public class WriteProcessingCallback {
  private ServerSideValueBean valueBean;
  private WriteProcessingCallbackParams params;
  protected BindingSet bindingSet;

  public static enum ROW_TYPE {
    M,I,D
  }

  public WriteProcessingCallback() {
    super();
  }

  /**
   * set binding-set this instance operates on
   * @param bindingSet
   */
  public void setBindingSet(BindingSet bindingSet){
    this.bindingSet = bindingSet;
  }

  public void setParams(WriteProcessingCallbackParams params) {
    this.params = params;
  }

  /**
   * sets the valuebean
   * @param valueBean
   */
  public void setValueBean(ServerSideValueBean valueBean) {
    this.valueBean = valueBean;
  }

  protected WriteProcessingCallbackParams getParams() {
    return params;
  }

  /**
   * perform initialization, read params, etc prior to call {@link #endHeader(List, List, Collection)} or {@link #endDataRow(ROW_TYPE, List, List)},
   * at this point any other configurations members are already set
   *
   */
  public void initialize(){
  }

  /**
   * @return the value bean for server values, is optional and may be null
   */
  protected ServerSideValueBean getValueBean() {
    return valueBean;
  }

  /**
   * is called once WRS header has been read, the implementation may modify either data provided,
   * at this point the serverSideValueBean and bindingSet are already initialized
   *
   * @param columns
   * @param columnTypes
   * @param keyColumnNames
   * @throws Exception  
   */
  public void endHeader(List<BindingItem> columns, List<Integer> columnTypes, Collection<String> keyColumnNames) throws Exception {

  }

  /**
   * is called once WRS row has been read, the implementation may modify data provided,
   * at this point the serverSideValueBean and bindingSet are already initialized
   *
   * @param rowType depending on the rowtype cValues and oValues change semantics, i.e: wrs:C in wrs:I vs wrs:C in wrs:M
   * @param cValues list of values of wrs:C columns
   * @param oValues list of values of wrs:O columns
   * @throws Exception  
   */
  public void endDataRow(ROW_TYPE rowType, List<String> cValues, List<String> oValues)  throws Exception {

  }

  /**
   * The BindingItems whose new value this callback sets on the server, available after {@link #initialize()}.
   * SubjectFilters on write run before the BindingSet's callbacks, they trust these values instead of coming up with their own (auto-fill or "Ambiguous"),
   * see {@link SubjectFilterOnWriteCallback#setTrustedBiIds}. Override this if the callback sets a BindingItem which may be limited by SubjectFilters.
   * @return bRef -> isCoalesce (false: always set, whatever the client sent, true: only set if the client sent no value), default is none
   */
  public Map<String, Boolean> getServerSetBindingItems() {
    return Collections.emptyMap();
  }

  /**
   * The value this callback sets for a BindingItem of {@link #getServerSetBindingItems()}, evaluated outside of writing a Wrs.
   * Used by the data upload, which writes with INSERT ... SELECT, so it takes over only these values, once per upload, and does not call {@link #endDataRow}.
   * Override this together with {@link #getServerSetBindingItems()} for the callback to apply to data uploads as well
   * @param bRef
   * @return the value
   * @throws UnsupportedOperationException if the callback does not provide its values outside of writing a Wrs, the default
   */
  public String getServerSetValue(String bRef) {
    throw new UnsupportedOperationException(getClass().getName() + " does not provide its server set values outside of writing a Wrs, like for the data upload");
  }

  /**
   * Get pos of a BindingItem in the list of columns
   * @param columns
   * @param bindingItemId
   * @return
   */
  protected int indexOf(List<BindingItem> columns, String bindingItemId ) {
    return IntStream.range(0, columns.size())
        .filter(idx -> columns.get(idx).getId().equals(bindingItemId) )
        .findFirst()
        .orElse(-1);
  }
}
