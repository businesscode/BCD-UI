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
"use strict";
/**
 * @fileoverview
 * Container file for the DataProvider class.
 */


/**
 * A data provider is an abstract class on top of the {@link bcdui.core.AbstractExecutable},
 * extending it by data-related functions (like getName, getData, data modification events).
 * The name is filled with the id by default or set from the "name" argument.
 * getData() is abstract and must be provided by sub-classes.
 *
 * <br/>Most common implementations are:
 * {@link bcdui.core.StaticModel} &bull;
 * {@link bcdui.core.SimpleModel} &bull;
 * {@link bcdui.core.ModelWrapper}
 *
 * <br/>Further implementations:
 * {@link bcdui.core.AsyncJsDataProvider} &bull;
 * {@link bcdui.core.StringDataProvider} &bull;
 * {@link bcdui.core.DataProviderHtmlAttribute} &bull;
 * {@link bcdui.core.RequestDocumentDataProvider} &bull;
 * {@link bcdui.core.DataProviderWithXPathNodes} &bull;
 * {@link bcdui.core.DataProviderWithXPath} &bull;
 * {@link bcdui.core.DataProviderHolder} &bull;
 * {@link bcdui.core.DataProviderAlias} &bull;
 * {@link bcdui.core.ConstantDataProvider} &bull;
 * {@link bcdui.core.PromptDataProvider}
 *
 * @extends bcdui.core.AbstractExecutable
 * @abstract
 */
bcdui.core.DataProvider = class extends bcdui.core.AbstractExecutable
{
  /**
   * @description
   * Calls the initializer of {@link bcdui.core.AbstractExecutable} and additionally sets
   * the name property. This property is filled from the "args" parameter
   * map or set to the "id" if there is no "args.name" value in the map.
   * <p>
   *   In contrast to the id property the name does not need to be globally unique,
   *   Instead, it should be unique within the scope it is used for. For example
   *   if the data provider is passed to a {@link bcdui.core.TransformationChain} the name should
   *   be unique for within this TransformationChain object.
   * </p>
   * @param {object} args
   */
  constructor(args)
    {
      var bcdPreInit = args ? args.bcdPreInit : null;
      super(jQuery.extend(args, {
        bcdPreInit: function() {
          if (bcdPreInit)
            bcdPreInit.call(this);

            this.saveOptions = args.saveOptions;
      }}))



      /**
       * flag to monitor write/remove operations after last fire
       * @private
       */
      this._uncommitedWrites = false;

      /**
       * The name of the data provider. It must not be unique in contrast to the
       * id.
       * @type {string}
       * @private
       */
      this.name = "";

      if (typeof args.name == "undefined" || args.name == "" || args.name == null) {
        this.name = this.id;
      } else {
        this.name = args.name;
      }

      /**
       * The listeners to be informed when the data changes.
       * @type {Array<bcdui.core.StatusListener>}
       * @private
       */
      this.dataModificationListeners = [];
      /**
       * @private
       */
      this._currentGeneratedListenerId = 0;
      
      /**
       * @constant
       * @private
       */
      this.savingStatus = new bcdui.core.status.SavingStatus();
      /**
       * @constant
       * @type {bcdui.core.Status}
       * @example
       * if( model.getStatus() === model.savedStatus )
       *   ...
       */
      this.savedStatus = new bcdui.core.status.SavedStatus();
      /**
       * @constant
       * @type {bcdui.core.Status}
       */
      this.saveFailedStatus = new bcdui.core.status.SaveFailedStatus();

      // attach save handling only when we really have a dp which is able to save (simpleModel, autoModel, etc.)
      // especially NOT bcdui.core._ModelBeingUpdated
      if (this.saveOptions)
        this.addStatusListener(this._statusTransitionHandlerDp.bind(this));
    }

  /**
   * @inheritDoc
   */
  getClassName() {return "bcdui.core.DataProvider";}

  /**
   * @param statusEvent
   * @private
   */
  _statusTransitionHandlerDp(/* StatusEvent */ statusEvent)
    {
      if (statusEvent.getStatus().equals(this.savingStatus)) {
        /*
         * Start the save operation. At the present time we allow saving only to the
         * same URL we loaded data from.
         */
        this._save();
      } else if (statusEvent.getStatus().equals(this.savedStatus)) {
        /*
         * When the data has been successfully saved we can return to the
         * model's ready state again.
         */
        var newStatus = this._uncommitedWrites ? this.waitingForUncomittedChanges : this.getReadyStatus();
        this.setStatus(newStatus);
      }
    }

    /**
     * Sends the current data to the original URL
     */
    sendData(args)
      {
        if (this.status.equals(this.savingStatus)) {
          bcdui.log.warn("sendData skipped, because the model is already in saving state.");
          return;
        }
        if (!this.status.equals(this.getReadyStatus())) {
          throw Error("Cannot send data when the model is not in ready state.");
        }
        this.sendDataArgs = args;
        this.setStatus(this.savingStatus);
      }

    /**
     * @private
     */
    _save()
      {
        if (! this.saveOptions || !this.saveOptions.urlProvider)
          throw Error("Cannot send data due to missing save options.");

        var saveUrl = this.saveOptions.urlProvider.getData();
        /*
         * Remove unnecessary parameters from URL.
         */
        saveUrl = saveUrl.replace(/^([^?]+).*$/, "$1");
        var p = {
          url: saveUrl,
          doc: this.dataDoc,
          onSuccess: function(domDocument) {

            // a custom onSuccess call will be triggered on the next ready state (either reload or saved -> ready)
            if (this.saveOptions.onSuccess)
              this.onReady({ onSuccess: this.saveOptions.onSuccess.bind(this), onlyFuture: true, onlyOnce: true });
            // same for a pending saveData() Promise
            const pending = this._takeSaveDataPending();
            if (pending)
              this.onReady({ onSuccess: pending.resolve, onlyFuture: true, onlyOnce: true });

            // dirty model will become clean by saving it (and so we reach ready state)
            this._uncommitedWrites = false;

            // in case of a reload we only want to generate 1 ready status event
            // this.setStatus(this.savedStatus); would generate one and the reload finish will generate another one
            // to avoid this, we set the initializedStatus directly (without the event firing in the function).
            //  We need to set it since execute requires it to change into loading state
            if (this.saveOptions.reload) {
              this.status = this.initializedStatus;
              this.execute(true);
            }
            else
              this.setStatus(this.savedStatus); // otherwise we set it 'normally' with firing events

          }.bind(this),
          onFailure: function(msg, jqXHR, textStatus, errorThrown) {
            bcdui.log.error({id: this.id, message: "BCD-UI: Failed saving model: '"+this.id+"', '"+msg+"'"});
            // Like for loading, see SimpleModel, jqXHR gives access to the HTTP status, it is not given for a SOAP fault in a successful response
            this.lastFailureStatus = {msg, jqXHR, textStatus, errorThrown};
            this.setStatus(this.saveFailedStatus);
            if (this.saveOptions.onFailure)
              this.saveOptions.onFailure(msg, jqXHR, textStatus, errorThrown);
            const pending = this._takeSaveDataPending();
            if (pending)
              pending.reject(this.lastFailureStatus);
          }.bind(this),
          onWrsValidationFailure: function(rwsValidationResult) {
            bcdui.log.warn("wrs validation failure");
            this.dataDoc.selectSingleNode("wrs:Wrs/wrs:Header").appendChild(this.dataDoc.importNode(rwsValidationResult, true));
            var newStatus = this._uncommitedWrites ? this.waitingForUncomittedChanges : this.getReadyStatus();
            this.setStatus(newStatus);
            if (this.saveOptions.onWrsValidationFailure)
              this.saveOptions.onWrsValidationFailure();
            // The model is ready again, but the data was not saved
            const pending = this._takeSaveDataPending();
            if (pending)
              pending.reject({ msg: "Server side validation failed", wrsValidationResult: rwsValidationResult });
          }.bind(this)
        };
        // jQuery.ajax calls error with (jqXHR, textStatus, errorThrown), p.onFailure expects the message first like xmlLoader
        const onAjaxError = (jqXHR, textStatus, errorThrown) => p.onFailure("Posting '" + p.url + "' failed.", jqXHR, textStatus, errorThrown);

        // transform model if saveChain is provided or wrs model is used or dp is not a simple model
        var mw = null;
        var saveChain = [];
        if (this.saveOptions && this.saveOptions.saveChain) {
          if (Array.isArray(this.saveOptions.saveChain))
            saveChain = this.saveOptions.saveChain;
          else
            saveChain.push(this.saveOptions.saveChain);
        }
        // if wrs dp, we add a cleanup chain step
        if (this.getData().selectSingleNode && this.query("/*/wrs:Data") != null) {
          // get rid of wrs:R rows to reduce data for saving and order data for avoiding key constraint issues
          // this is done in js since Chrome/Edge got a XSLT limitation (text content of a node can be 10MB max)
          const prepareToPost = function(doc, args) {
            const newDoc = bcdui.core.browserCompatibility.cloneDocument(doc);
            bcdui.core.removeXPath(newDoc, "/*/wrs:Data/wrs:*", false);
            const dataRoot = newDoc.selectSingleNode("/*/wrs:Data");
            Array.from(doc.selectNodes("/*/wrs:Data/wrs:D")).forEach(function(row) { dataRoot.appendChild(row.cloneNode(true)); });
            Array.from(doc.selectNodes("/*/wrs:Data/wrs:M")).forEach(function(row) { dataRoot.appendChild(row.cloneNode(true)); });
            Array.from(doc.selectNodes("/*/wrs:Data/wrs:I")).forEach(function(row) { dataRoot.appendChild(row.cloneNode(true)); });
            return newDoc;
          };
          saveChain.push(prepareToPost);
        }
        // to use it as wrapper inputModel, we need the current model in ready state, so we take its data into a temporary staticModel 
        if (saveChain.length > 0) {
          var sendModel = new bcdui.core.StaticModel({data: this.serialize()});
          mw = new bcdui.core.ModelWrapper({chain: saveChain, parameters: this.saveOptions.saveParameters, inputModel: sendModel});
        }
        else if (this.type != "bcdui.core.SimpleModel")
          mw = new bcdui.core.StaticModel({data: this.serialize()});

        // if we use a wrapper, we need to wait for readiness
        if (mw) {
          mw.onceReady({
            executeIfNotReady: true
          , onSuccess: function() {
              p.doc = mw.getData();  // do not forget to use the new document

              // if we got a WRS model but nothing to post, skip posting
              if (p.doc.selectSingleNode) {
                if (p.doc.selectSingleNode("/*/wrs:Data") != null && p.doc.selectSingleNode("/*/wrs:Data/wrs:*") == null)
                  p.onSuccess(p.doc);
                else
                  bcdui.core.xmlLoader.post(p);
              }
              else {
                jQuery.ajax({
                  method:  (this.sendDataArgs && this.sendDataArgs.method) || "POST",
                  mimeType: this.mimeType,
                  contentType: this.mimeType,
                  url : p.url,
                  data: mw.serialize(),
                  success : p.onSuccess,
                  error : onAjaxError
                });
              }
            }.bind(this)
          , onFailure: function() {
              bcdui.log.error({id: this.id, message: "BCD-UI: Failed transforming save model: '" + this.id});
              this.lastFailureStatus = { msg: "Failed transforming save model: '" + this.id + "'" };
              this.setStatus(this.saveFailedStatus);
              const pending = this._takeSaveDataPending();
              if (pending)
                pending.reject(this.lastFailureStatus);
            }.bind(this)
          });
        }
        // otherwise we can post the data directly
        else {
          if (this.getData().selectSingleNode)
            bcdui.core.xmlLoader.post(p);
          else {
            jQuery.ajax({
              method:  (this.sendDataArgs && this.sendDataArgs.method) || "POST",
              mimeType: this.mimeType,
              contentType: this.mimeType,
              url : p.url,
              data: this.serialize(),
              success : p.onSuccess,
              error : onAjaxError
            });
          }
        }
      }

  /**
   * @private
   */
  _generateModificationListenerId()
    {
      return "listener" + this._currentGeneratedListenerId++;
    }

  /**
   * @private
   */
  _extractIdFromModificationListener(/* Function|Object */ listener)
    {
      if (listener.getId && bcdui.util.isFunction(listener.getId)) {
        return listener.getId();
      } else if (typeof listener.id != "undefined") {
        return listener.id;
      }
      return null;
    }

  /**
   * This informs modification listeners, registered via {@link bcdui.core.DataProvider#onChange onChange(args)}, that a change set was completed
   * and data is consistent again.
   * @example
   * // Use of data modification events
   * var model = new bcdui.core.StaticModel({ data: { value: 3 } });
   * model.execute();
   * model.onChange( function(m) {
   *   console.log(m.getData().value);
   * });
   * model.getData().value ++;
   * model.fire(); // console prints '4'
   */
    fire() {
      this._uncommitedWrites = false;
      this._fire(false);
    }

  /**
   * Getter for the name of the data provider. This name is for example used
   * to set parameters names of a {@link bcdui.core.TransformationChain}.
   * @return {string} The name of the data provider. This name should be unique
   * within the scope it is used and is usually not globally unique (as the id).
   */
  getName()
    {
      return this.name;
    }

  /**
   * Access to the data of this DataProvider for read and modification access
   * @return {*} The data provided by the specific sub-class.
   * @abstract
   */
  getData()
    {
      // To be overwritten by the concrete subclass
      throw Error("Abstract method: bcdui.core.DataProvider.getData");
    }

  /**
   * Convenience method for debugging showing data in a prompt for copy-and-paste
   */
  promptData()
  {
    if(this.getReadyStatus()!=this.getStatus())
      prompt(this.id,"Data provider is not yet ready");
    else if( this.getData().selectSingleNode )
      prompt(this.id,new XMLSerializer().serializeToString(this.getData()));
    else if( typeof this.getData() === "object" )
      prompt(this.id, JSON.stringify(this.getData()) );
    else
      prompt(this.id,this.getData());
  }

  /**
   * Useful for debugging.
   * @return {string} A short string summary of this object.
   */
  toString()
    {
      return "[bcdui.core.DataProvider: id = " + this.id + ", name = " + this.name + "]";
    }

  /**
   * @return {string} Human readable message, which DataProviders, this DataProvider depends on, are not currently in ready state
   */
  debugIsWaitingFor()
    {
      var message = "Dataprovider '"+this.id+"' is waitig for ";
      if( this.dataproviders )
        message += this.dataproviders.filter(function(e){return ! e.getStatus().equals( this.getReadyStatus() )}).map(function(e){return e.id});
      else
        message += "no data provider";
      return message + " to become ready.";
    }

  /**
   * @return {string} Human readable message about the current state state
   */
  debugStatus()
    {
      var message = "Dataprovider '"+this.id+"' is in state '"+this.getStatus().toString()+"'";
      if( this.getStatus().equals( this.getReadyStatus() ) )
        message += ", which is the ReadyStatus";
      else
        message += ". ReadyState would be '"+this.getReadyStatus().toString()+"'";
      return message;
    }

  /**
   * transforms a xpath string with placeholders. A value with an apostrophe gets translated into a concat statement.
   * @param {string} xPath - xPath pointing to value (can include dot template placeholders which get filled with the given fillParams)
   * @param {Object} [fillParams] - array or object holding the values for the dot placeholders in the xpath. Values with "'" get 'escaped' with a concat operation to avoid bad xpath expressions
   * @return {string} final xPath with filled in values for possibly existing placeholders 
   * @private
   */
  _getFillParams(fillParams, xPath){
    return bcdui.util.interpolateXPath(fillParams, xPath);
  }

  /**
   * Reads the string value from a given xPath (or optionally return default value).
   * @param {string} xPath - xPath pointing to value (can include dot template placeholders which get filled with the given fillParams)
   * @param {Object} [fillParams] - array or object holding the values for the dot placeholders in the xpath. Values with "'" get 'escaped' with a concat operation to avoid bad xpath expressions 
   * @param {string} [defaultValue] - default value in case xPath value does not exist
   * @return {string} text value stored at xPath (or null if no text was found and no defaultValue supplied)
   */
  read(xPath, fillParams, defaultValue) {
    var def = (typeof fillParams == "string") ? fillParams : defaultValue;
    if (this.getData() == null) return (def === undefined ? null : def);
    return bcdui.wrs.wrsUtil.read(this.getData(), xPath, fillParams, defaultValue);
  }

  /**
   * gets a column id pos map of the current wrs based doc
   * @return {Object} object holding the column position for each wrs header column c element 
   * @private
   */
   _getColumnPosByBRef() {
    let columnPosByBRef = {};
    const headerCols = Array.from(this.queryNodes("/*/wrs:Header/wrs:Columns/wrs:C"));
    headerCols.forEach(function (e) { columnPosByBRef[e.getAttribute("id")] = parseInt(e.getAttribute("pos") || "0", 10); });
    if (headerCols.length == 0)
      throw Error("data provider "+this.id+" is not WRS based or has no header columns");
    return columnPosByBRef;
  }

  /**
   * Checks whether a string is a valid WRS date (YYYY-MM-DD) or timestamp (YYYY-MM-DDTHH:MM:SS / YYYY-MM-DD HH:MM:SS).
   * Appends Z to force UTC so toISOString() round-trips cleanly for comparison.
   * Any overflow (e.g. Feb 30) or malformed input causes a mismatch and returns false.
   * @param {string} v - the value to check
   * @param {boolean} isTimestamp - true for TIMESTAMP, false for DATE
   * @return {boolean}
   * @private
   */
  _isValidWrsDate(v, isTimestamp) {
    if (!isTimestamp) {
      const d = new Date(v + "T00:00:00Z");
      return !isNaN(d) && d.toISOString().slice(0, 10) === v;
    } else {
      const iso = v.replace(" ", "T");
      const d = new Date(iso + "Z");
      return !isNaN(d) && d.toISOString().slice(0, 19) === iso;
    }
  }

  /**
   * Validates a single cell value against WRS column header constraints.
   * @param {string} value - the cell value as string; pass "" for null/empty
   * @param {Object} colMeta - one column object from tblGetColumnMetadata (attribute names as-is, e.g. "type-name")
   * @return {string[]} array of wrsValidationErrorCode strings
   * @private
   */
  _wrsValidateCellValue(value, colMeta) {
    const errors = [];
    const type = colMeta["type-name"] || "";

    // NULLABLE check. If it fails, no value is there so we can stop the check here
    const isEmpty = value === "" || value === null || value === undefined;
    if (colMeta["nullable"] === "0" && isEmpty) {
      errors.push("bcd_ValidNullable");
      return errors;
    }
    // Empty value in a nullable column is always valid, remaining checks need a value
    if (isEmpty)
      return errors;

    // NUMERIC check, optional sign, digits with optional fraction (also "1." and ".5") and optional exponent
    if (/DECIMAL|DOUBLE|FLOAT|NUMERIC|REAL/.test(type) && !/^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?$/.test(value))
      errors.push("bcd_ValidTypeName_NUMERIC");

    // INTEGER check, covers all integer types
    if (/^(TINYINT|SMALLINT|INTEGER|BIGINT)$/.test(type) && !/^[+-]?\d+$/.test(value))
      errors.push("bcd_ValidTypeName_INTEGER");

    // DISPLAY SIZE check (VARCHAR / CHAR)
    if (/VARCHAR|CHAR/.test(type) && colMeta["display-size"]) {
      const displaySize = Number.parseInt((colMeta["display-size"]));
      if(displaySize > 0 && value.toString().length > displaySize)
        errors.push("bcd_ValidDisplaySize");
    }

    // SCALE check
    // Only if a scale is given, floating point types like DOUBLE usually have none
    if (/DECIMAL|DOUBLE|FLOAT|NUMERIC|REAL/.test(type) && colMeta["scale"] != null && colMeta["scale"] !== "") {
      const dotIdx = value.toString().indexOf(".");
      if(dotIdx !== -1 && value.toString().substring(dotIdx + 1).length > parseInt(colMeta["scale"], 10))
        errors.push("bcd_ValidScale");
    }

    // DATE / TIMESTAMP check
    if (type === "DATE" && value !== "" && !this._isValidWrsDate(value, false))
      errors.push("bcd_ValidTypeName_DATE");
    if (type === "TIMESTAMP" && value !== "" && !this._isValidWrsDate(value, true))
      errors.push("bcd_ValidTypeName_TIMESTAMP");

    // REFERENCES check
    if (colMeta.references && value !== "" && !new Set(colMeta.references.map(r => r.value)).has((""+value)))
      errors.push("bcd_ValidReferences");

    return errors;
  }

  /**
   * read the data from a wrs, filter via xpath and return data as an object array
   * @param {string[]} columns - positive list of column
   * @param {Object} xPathTemplate - xPath template which is used for reading (filtered) data (can have {{=it.}}) object references)
   * @param {string} templateObj   - object holding the values for the placeholders in the xPathTemplate
   * @return {WrsJsRow[]} holding row objects `{ row, wrsC, wrsA, wrsO }`, see {@link bcdui.core.DataProvider#tblSelect}
   * @private
   */
  _getDataFromTemplate(columns, xPathTemplate, templateObj) {
    // Resolve the requested columns to their positions once, unknown columns are reported once and skipped
    const columnPosByBRef = this._getColumnPosByBRef();
    const colIdsByPos = [];
    const colIds = [];
    columns.forEach(colId => {
      if (typeof columnPosByBRef[colId] != "undefined") {
        colIdsByPos[columnPosByBRef[colId] - 1] = colId;
        colIds.push(colId);
      }
      else
        bcdui.log.warn("illegal column " + colId + " requested in " + this.id);
    });

    // Same conversion as bcdui.wrs.wrs2Js, wrsC and wrsO get the requested columns in the requested order
    return Array.from(this.queryNodes(xPathTemplate, templateObj)).map(bcdui.wrs._createRow2Js(colIdsByPos, colIds));
  }

  /**
   * Row id given either as args.rowId or as args.row.id, the latter allows passing a row returned by tblSelect as is
   * @private
   */
  _tblRowId(args) {
    return args.rowId ?? args.row?.id;
  }

  /**
   * True if a row is given but without id, for example a row of wrs:References. Without this guard, such a call would affect all rows
   * @private
   */
  _tblRowWithoutId(args, fnName) {
    if (args.row && this._tblRowId(args) == null) {
      bcdui.log.warn(fnName + "() called with a row without id in " + this.id + ", nothing done");
      return true;
    }
    return false;
  }

  /**
   * generate a filter xpath
   * @param {Object} filter - object holding requested filter conditions, e.g. { country: 'DE', flag: true } 
   * @return {string} wrs row filter condition as an xpath
   * @private
   */
  _buildXPathTemplate(filter) {
    const columnPosByBRef = this._getColumnPosByBRef();
    let xPaths = [];
    for (let c in filter) {
      if (typeof columnPosByBRef[c] != "undefined") {
          xPaths.push(
            (filter[c] === null)
            ? "wrs:C["+columnPosByBRef[c]+"]/wrs:null"
            : "wrs:C["+columnPosByBRef[c]+"]='{{=it." + c + "}}'"
          );
      }
      else
        bcdui.log.warn("illegal column " + c + " requested in " + this.id);
    }

    return (xPaths.length == 0 ? "" : "[" + xPaths.join(" and ") + "]");
  }

  /**
   * xPath addressing the Wrs data rows, deleted rows (wrs:D) are excluded
   * @return {string} xPath of the data rows, ready to be extended by a predicate
   * @private
   */
  _rowsXPath() {
    return "/*/wrs:Data/wrs:*[not(self::wrs:D)]";
  }

  /**
   * XPath predicate for args.filter, ready to be appended to _rowsXPath(), values are already filled in
   * @param {Object} args - holding filter and filterParams, see {@link bcdui.core.DataProvider#tblSelect}
   * @return {string} predicate including [ ] or "" if there is no filter
   * @private
   */
  _tblFilterXPath(args) {
    const filter = args?.filter;
    if (filter == null)
      return "";
    // Expression string or f:Filter element
    if (typeof filter === "string" || filter.nodeType)
      return "[" + bcdui.wrs.wrsUtil.filterToXPath(this.getData(), filter, args.filterParams) + "]";
    // Object with column values
    return this._getFillParams(filter, this._buildXPathTemplate(filter));
  }

  /**
   * Returns an array of row ids (wrs:R/@id) of the rows matching the filter.
   * If no filter is given, all row ids are returned. Deleted rows (wrs:D) are excluded.
   * The order of ids matches the order of the rows in the Wrs.
   * @param {object} args
   * @param {(Object|string|Element)} [args.filter]       - rows to be returned, one of
   *    - an object holding cell values, all of which must match, for example `{ country: 'DE', flag: true }`, null matches wrs:null
   *    - a filter expression, for example `"country != 'DE' and (sales >= :minSales or sales = '')"`, see {@link bcdui.wrs.wrsUtil.filterToXPath} for syntax and limitations
   *    - an f:Filter, f:And, f:Or, f:Not or f:Expression element, for example the filterElement of an AutoModel
   * @param {Object}  [args.filterParams] - values for :name placeholders in a filter expression, for example `{ minSales: 1000 }`
   * @returns {Array<string>} row ids
   */
  tblGetRowIds(args) {
    const xPath = this._rowsXPath() + this._tblFilterXPath(args) + "/@id";
    const rowIds = Array.from( this.queryNodes(xPath) ).map( rId => rId.text );
    return rowIds;
  }

  /**
   * Returns an array of columns of a Wrs with their metadata attributes like id, caption, type-name etc.
   * Includes id, caption, pos, type-name, display-size, scale, isKey, nullable, wrsA, references etc.
   * The exact attributes depend on bcdui/bnd/wrsAttributes in your web.xml
   * For example: ```js
   *  [ { id: 'ctr', bRef: 'ctr', caption: 'Country', pos: '1', 'type-name': 'VARCHAR' },
   *    { id: 'state', caption: 'State', pos: '2', 'type-name': 'NUMERIC',
   *      wrsA: [ { name: "attr1", id: "attr1", bRef: "ctr_size", "type-name": "VARCHAR", caption="Country Name", "display-size": "22", nullable: "1" } ],
   *      references: [ {value: '#e00', caption: 'Red'}, {value: '#0e0', caption: 'Green'} ]
   *    }
   *  ]
   * ```
   * @param {object} [args]
   * @param {Array<string>} [args.columns] Limit to these column ids
   * @param {boolean} [args.doSort=false] Sort the columns according to the given columns list. If not given, the columns are returned in the order they are defined in the WRS.
   * @returns {Array<Object>} column metadata
   */
  tblGetColumnMetadata(args) {
    const columns = args?.columns;
    const doSort = !!args?.doSort;

    let cols = [];
    let colNodes = Array.from( this.queryNodes("/*/wrs:Header/wrs:Columns/wrs:C") );
    // We may not want all columns
    if( !!columns ) {
      colNodes = colNodes.filter(function (c) { return columns.includes(c.id) });
      if(colNodes.length !== columns.length) {
        const missing = columns.filter(c => !colNodes.some(n => n.id === c));
        console.error("Requested non-existing columns for '"+this.id+"' in tblGetColumnMetadata(): "+missing.join(", "));
      }
    }
    let that = this;
    colNodes .forEach(function(e) {
      const col = {};

      // Add attributes
      e.getAttributeNames().forEach(function(a) {
        col[a] = e.getAttribute(a);
      });

      // Child elements wrs:A and wrs:References
      const colXpath = "/*/wrs:Header/wrs:Columns/wrs:C[@id='"+e.getAttribute("id")+"']";

      // Collect wrs:A
      const wrsAXPath = colXpath + "/wrs:A";
      const wrsAs = [];
      Array.from( that.queryNodes(wrsAXPath) ).forEach(function(wrsANode) {
        const XMLNS = 'http://www.w3.org/2000/xmlns/';
        const wrsA = Object.fromEntries(
          Array.from(wrsANode.attributes).filter(a => a.namespaceURI !== XMLNS).map(a => [a.name, a.value])
        );
        wrsAs.push(wrsA);
      });
      if( wrsAs.length > 0 ) col.wrsA = wrsAs;

      // Collect wrs:References//wrs:C, which is a limitation of allowed values
      const refValues = [];
      const refColXpath = colXpath + "/wrs:References/wrs:Wrs/wrs:Data/wrs:R/wrs:C[1]";
      Array.from( that.queryNodes(refColXpath) ).forEach(function(refsNode) {
        refValues.push( { value: refsNode.text, caption: refsNode.getAttribute("caption") } );
      });
      if( refValues.length > 0 ) col.references = refValues;

      // Add col to list
      cols.push(col);
    });

    // We may want a specific order
    if( !!columns && doSort ) {
      cols.sort(function(a, b) { return columns.indexOf(a.id) - columns.indexOf(b.id); });
    }

    return cols;
  }

  /**
   * Inserts a new row in the Wrs. The property names of wrsC and wrsA match the Wrs header ids.
   * A row returned by tblSelect can be passed as is, its row (id and bcdType) and wrsO are ignored, the new row gets a new id.
   * @param {Object}  args             - parameter bag
   * @param {Object}  [args.wrsC]      - cell values to be inserted, e.g. `{ country: 'DE', flag: true }`
   * @param {Object}  [args.wrsA]      - wrs:A attributes of the cells, e.g. `{ country: { caption: 'Germany' } }`, see {@link bcdui.core.DataProvider#tblUpdate}
   * @param {boolean} [args.rmi=true]  - use wrs:I syntax when this is true, otherwise wrs:R is used, rmi=true also prefills default values
   * @param {boolean} [args.fire=true] - lets the listeners know, that the update was finished
   * @return {string} row id of newly inserted row
   *
   * @example
   * // Wrs has columns with matching ids wrs:header/wrs:Columns/wrs:C/@id='author' etc
   * myModel.tblInsert({ wrsC: {author: 'Descartes', title: "Principles of Philosophy", year: "1644"} });
   */
  tblInsert(args) {
    args = args || {};
    const rmi = args.rmi !== false;
    const doFire = args.fire !== false;
    const columnCount = this.queryNodes("/*/wrs:Header/wrs:Columns/wrs:C").length;
    if (columnCount == 0)
      throw Error("data provider "+this.id+" is not WRS based or has no header columns");
    const prefix = (rmi ? "I" : "R");
    let newIdCount = this.queryNodes("/*/wrs:Data/wrs:*").length + 1;
    while (this.query("/*/wrs:Data/wrs:" + prefix + "[@id='" + prefix + newIdCount + "']") != null)
      newIdCount++;
    const newId = prefix + newIdCount;
    bcdui.core.createElementWithPrototype(this.getData(), "/*/wrs:Data/wrs:" + prefix + "[@id='" + newId + "']/wrs:C[" + columnCount + "]");
    this.tblUpdate({rmi: rmi, fire: doFire, rowId: newId, wrsC: args.wrsC, wrsA: args.wrsA});
    return newId;
  }

  /**
   * Updates one or multiple Wrs rows with given data.
   * Either a single row (via rowId or row.id) or single/multiple ones (via filter). Deleted rows (wrs:D) are never updated.
   * The property names of filter, wrsC and wrsA refer to the columns ids. Columns not given in wrsC or wrsA are left untouched.
   * A row returned by tblSelect can be passed as is, its row.id then identifies the row to be updated, its row.bcdType and wrsO are ignored.
   * @param {Object}  args             - parameter bag
   * @param {Object}  [args.wrsC]      - cell values to be updated. This sets 2 columns `{ country: 'DE', flag: true }`
   * @param {Object}  [args.wrsA]      - wrs:A attributes of the cells to be set, also for columns not given in wrsC. Any attribute name is allowed, not only those declared in the header.
   *    Example `wrsA: { countryCol: { caption: 'Germany', flag: true } }` becomes `<wrs:C caption='Germany' flag='true'>someValue</wrs:C>`.
   *    An attribute value null removes the attribute, undefined leaves it untouched.
   * @param {(Object|string|Element)} [args.filter]       - affected row(s), one of
   *    - an object holding cell values, all of which must match, for example `{ country: 'DE', flag: true }`, null matches wrs:null
   *    - a filter expression, for example `"country != 'DE' and (sales >= :minSales or sales = '')"`, see {@link bcdui.wrs.wrsUtil.filterToXPath} for syntax and limitations
   *    - an f:Filter, f:And, f:Or, f:Not or f:Expression element, for example the filterElement of an AutoModel
   * @param {Object}  [args.filterParams] - values for :name placeholders in a filter expression, for example `{ minSales: 1000 }`
   * @param {boolean} [args.rmi=true]  - use wrs:M syntax when this is true, otherwise row columns element name is not touched
   * @param {boolean} [args.fire=true] - lets the listeners know, that the update was finished
   * @param {string}  [args.rowId]     - id specifying row which should be updated (or use row.id or filter)
   * @param {Object}  [args.row]       - row as returned by tblSelect, row.id specifies the row which should be updated
   * @return {number} count of updated rows
   *
   * @example
   * // Update sales information for a book
   * myModel.tblUpdate({ wrsC: {sold: 16, lastSold: new Date()},
   *                     filter: {author: 'Descartes', title: "Principles of Philosophy"} });
   * @example
   * // Update all values for 'AT', for example, even it has 3 sites
   * myModel.tblUpdate({ wrsC: {supervisor: 'Karl Popper'}, filter: {country: 'AT'} });
   * @example
   * // Mark all rows with low sales outside of DE, using a filter expression
   * myModel.tblUpdate({ wrsA: {sales: {low: true}}, filter: "country != 'DE' and sales < :limit", filterParams: {limit: 1000} });
   * @example
   * // Set a value and an attribute of the same cell
   * myModel.tblUpdate({ rowId: 'R1', wrsC: {country: 'DE'}, wrsA: {country: {caption: 'Germany'}} });
   */
  tblUpdate(args) {
    args = args || {};
    if (this._tblRowWithoutId(args, "tblUpdate"))
      return 0;
    const values = args.wrsC || {};
    const wrsA = args.wrsA || {};
    const rmi = args.rmi !== false;
    const doFire = args.fire !== false;
    const columnPosByBRef = this._getColumnPosByBRef();
    const argsRowId = this._tblRowId(args);
    const rowIds = argsRowId
      ? [argsRowId]
      : Array.from(this.queryNodes(this._rowsXPath() + this._tblFilterXPath(args) + "/@id")).map(function(r) { return r.text || ""}).filter(function(f) { return f != ""; });

    let updatedCount = 0;
    rowIds.forEach(function(rowId) {
      const rowNode = this.query(this._rowsXPath() + "[@id='{{=it.rowId}}']", {rowId: rowId});
      if (rowNode != null) {
        updatedCount++;
        // A column may come with a value, with wrsA attributes or with both
        const colIds = new Set([...Object.keys(values), ...Object.keys(wrsA)]);

        for (const v of colIds) {
          if (typeof columnPosByBRef[v] != "undefined") {
            const hasValue = Object.prototype.hasOwnProperty.call(values, v);
            let node = null;
            if (rmi) {
              node = hasValue
                ? bcdui.wrs.wrsUtil.setCellValue(this.getData(), rowId, columnPosByBRef[v], values[v])
                // attribute-only change, still turns wrs:R into wrs:M with wrs:O, so the change is saved
                : bcdui.core.createElementWithPrototype(this.getData(), this._getFillParams({rowId: rowId}, "/*/wrs:Data/wrs:*[@id='{{=it.rowId}}']/wrs:C[" + columnPosByBRef[v] + "]"));
            } else {
              node = rowNode.selectSingleNode("wrs:C["+columnPosByBRef[v]+"]");
              if (node != null && hasValue) {
                if (values[v] === null) {
                  node.text = "";
                  bcdui.core.browserCompatibility.appendElementWithPrefix(node, "wrs:null");
                }
                else
                  node.text = values[v];
              }
            }
            // wrsA[v] are the attributes of our column and wrsA[v][k] is the value of the attribute with name k
            // null removes the attribute, undefined leaves it untouched, everything else is written as string
            if( node && wrsA[v]) {
              Object.keys(wrsA[v]).forEach( k => {
                if (wrsA[v][k] === null)
                  node.removeAttribute(k);
                else if (typeof wrsA[v][k] !== "undefined")
                  node.setAttribute(k, String(wrsA[v][k]));
              });
            }
          }
          else
            bcdui.log.warn("Illegal column " + v + " requested in " + this.id);
        }
      }
      else
        bcdui.log.warn("Illegal row " + rowId + " requested in " + this.id);
    }.bind(this));

    if (doFire) this.fire();

    return updatedCount;
  }

  /**
   * Delete Wrs rows. Either a single row (via rowId or row.id) or single/multiple ones via filter. Already deleted rows (wrs:D) are not touched.
   * The filter's property names refer to the columns ids. A row returned by tblSelect can be passed as is.
   * @param {Object}  args             - parameter bag
   * @param {(Object|string|Element)} [args.filter]       - affected row(s), one of
   *    - an object holding cell values, all of which must match, for example `{ country: 'DE', flag: true }`, null matches wrs:null
   *    - a filter expression, for example `"country != 'DE' and (sales >= :minSales or sales = '')"`, see {@link bcdui.wrs.wrsUtil.filterToXPath} for syntax and limitations
   *    - an f:Filter, f:And, f:Or, f:Not or f:Expression element, for example the filterElement of an AutoModel
   * @param {Object}  [args.filterParams] - values for :name placeholders in a filter expression, for example `{ minSales: 1000 }`
   * @param {boolean} [args.rmi=true]  - use wrs:M syntax when this is true, otherwise row columns element name is not touched
   * @param {boolean} [args.fire=true] - lets the listeners know, that the update was finished
   * @param {string}  [args.rowId]     - id specifying row which should be deleted (or use row.id or filter)
   * @param {Object}  [args.row]       - row as returned by tblSelect, row.id specifies the row which should be deleted
   * @return {number} count of removed rows
   * @example
   * // Update all values for 'AT', for example, even it has 3 sites
   * myModel.tblDelete({ filter: {country: 'AT'} });
   */
  tblDelete(args) {
    args = args || {};
    if (this._tblRowWithoutId(args, "tblDelete"))
      return 0;
    const rmi = args.rmi !== false;
    const doFire = args.fire !== false;
    const rowId = this._tblRowId(args);
    const xPathTpl = rowId
      ? this._getFillParams({rowId: rowId}, this._rowsXPath() + "[@id='{{=it.rowId}}']")
      : this._rowsXPath() + this._tblFilterXPath(args);
    const c = bcdui.core.removeXPath(this.getData(), xPathTpl, rmi)
    if (doFire) this.fire();
    return c;
  }

  /**
   * Selects an array of rows for a given filter. Deleted rows (wrs:D) are excluded.
   * Each row is an object {@link WrsJsRow} `{ row, wrsC, wrsA, wrsO }`, the same format as the data rows of {@link bcdui.wrs.wrs2Js}:
   *    row holds the attributes of the row element like id, plus bcdType for wrs:I and wrs:M rows (default R).
   *    wrsC holds the cell values and wrsA the wrs:A attributes of the cells, both by column id. wrsO holds the original values of wrs:M rows.
   *    wrsA and wrsO are left out if empty, e.g. `{ row: { id: 'R1' }, wrsC: { ctr: 'DE', high: '1434' }, wrsA: { high: { target: '1010' } } }`
   *    This is the same format as taken by {@link bcdui.core.DataProvider#tblUpdate} and {@link bcdui.core.DataProvider#tblInsert}.
   *
   *    Addressing cells by column id instead of position does not waste memory or performance:
   *    All wrsC objects of a result get their properties in the same order, so JavaScript engines let them share one internal "hidden class" (V8) or "shape" (other engines).
   *    The column ids are stored only once in that shape, each row only holds its values, quite like an array.
   *    See [Fast properties in V8](https://v8.dev/blog/fast-properties) and [Shapes and Inline Caches](https://mathiasbynens.be/notes/shapes-ics).
   *    This is one of the reasons to keep wrsA separated, we get equally shaped objects where this holds.
   * @param {Object}  args            - parameter bag
   * @param {(Object|string|Element)} [args.filter]       - rows to be selected, one of
   *    - an object holding cell values, all of which must match, for example `{ country: 'DE', flag: true }`, null matches wrs:null
   *    - a filter expression, for example `"country != 'DE' and (sales >= :minSales or sales = '')"`, see {@link bcdui.wrs.wrsUtil.filterToXPath} for syntax and limitations
   *    - an f:Filter, f:And, f:Or, f:Not or f:Expression element, for example the filterElement of an AutoModel
   * @param {Object}  [args.filterParams] - values for :name placeholders in a filter expression, for example `{ minSales: 1000 }`
   * @param {Array<string>}   [args.columns]  - string array of requested columns, if not given, all columns are returned
   * @return {WrsJsRow[]} Array of row objects `{ row, wrsC, wrsA, wrsO }` holding the requested data.
   * @example
   * // Select all rows with country 'DE'
   * let ret = myModel.tblSelect({ filter: { ctr: 'DE' } });
   * // ret equals [{row: {id: 'R1'}, wrsC: {ctr: 'DE', site: 'Hamburg', flag: 'true'}}, {row: {id: 'R2'}, wrsC: {ctr: 'DE', site: 'Berlin', flag: 'false'}}]
   * @example
   * // Select all book titles and publishing years for author 'Hobbes'
   * let ret = myModel.tblSelect({ filter: { author: 'Hobbes' }, columns: ['title', 'year'] });
   * // ret.map(r => r.wrsC) equals [{title: 'De Cive', year: '1642'}, {title: 'Problemata Physica', year: '1662'}]
   * @example
   * // Select all books not by Hobbes published before 1650, using a filter expression
   * let ret = myModel.tblSelect({ filter: "author != 'Hobbes' and year < :year", filterParams: { year: 1650 } });
   */
  tblSelect(args){
    args = args || {};
    const columns = args.columns || Array.from(this.queryNodes("/*/wrs:Header/wrs:Columns/wrs:C")).map(function (e) { return e.getAttribute("id"); });
    return this._getDataFromTemplate(columns, this._rowsXPath() + this._tblFilterXPath(args));
  }

  /**
   * Get the values of a single row, identified either by its `wrs:/@id`, or the first one matching the filter.
   * The filter's property names match the column ids. Deleted rows (wrs:D) are excluded.
   * @param {Object}  args                 - parameter bag
   * @param {(Object|string|Element)} [args.filter]       - the first matching row is returned, one of
   *    - an object holding cell values, all of which must match, for example `{ country: 'DE', flag: true }`, null matches wrs:null
   *    - a filter expression, for example `"country != 'DE' and (sales >= :minSales or sales = '')"`, see {@link bcdui.wrs.wrsUtil.filterToXPath} for syntax and limitations
   *    - an f:Filter, f:And, f:Or, f:Not or f:Expression element, for example the filterElement of an AutoModel
   * @param {Object}  [args.filterParams] - values for :name placeholders in a filter expression, for example `{ minSales: 1000 }`
   * @param {string}        [args.rowId]   - rowId of row which should be queried (or use row.id or filter)
   * @param {Object}        [args.row]     - row as returned by tblSelect, row.id specifies the row which should be queried
   * @param {Array<string>} [args.columns] - string array of requested columns, if not given, all columns are returned
   * @return {WrsJsRow} Row object `{ row, wrsC, wrsA, wrsO }` or undefined if there is no matching row, see {@link bcdui.core.DataProvider#tblSelect}
   * @example
   * // Select area and population for California
   * let ret = myModel.tblSelectRow({ filter: { ctr: 'US', state: 'CA' }, columns: ['area', 'population'] });
   * // ret.wrsC equals {area: '423.970', population: '39.538.223'}
   */
  tblSelectRow(args){
    args = args || {};
    if (this._tblRowWithoutId(args, "tblSelectRow"))
      return undefined;
    const rowId = this._tblRowId(args);
    if (rowId) {
      const columns = args.columns || Array.from(this.queryNodes("/*/wrs:Header/wrs:Columns/wrs:C")).map(function (e) { return e.getAttribute("id"); });
      return this._getDataFromTemplate(columns, this._rowsXPath() + "[@id='{{=it.rowId}}']", {rowId: rowId})[0];
    }
    return this.tblSelect(args)[0];
  }

  /**
   * Validates a set of column values against the WRS header constraints of this DataProvider, i.e., would these values be valid.
   * The check is purely client-side (no server round-trip): type, scale, display-size, nullable,
   * embedded header References, and key uniqueness within the loaded data are all covered.
   * Only columns present in args.wrsC are validated.
   * For a planned tblUpdate, provide rowId, row.id or filter to exclude the changed row from uniqueness check.
   * For a planned tblInsert, rowId is not needed as the uniqueness check is performed against all current loaded data.
   * The arguments match those of tblUpdate, i.e. a row returned by tblSelect can be passed as is.
   * @param {Object}  args            - parameter bag
   * @param {Object}  args.wrsC       - { colId: value } map of values to validate
   * @param {string}  [args.rowId]    - only needed for key uniqueness: identifies the row being validated so it is excluded from the duplicate check.
   *    If neither rowId, row.id nor filter is given, wrsC is treated like a new row to be inserted
   * @param {Object}  [args.row]      - alternative to parameter rowId, row as returned by tblSelect, row.id identifies the row
   * @param {(Object|string|Element)} [args.filter] - alternative to parameter rowId; first matching row is used, see {@link bcdui.core.DataProvider#tblSelect}
   * @param {Object}  [args.filterParams] - values for :name placeholders in a filter expression
   * @return {Array<{colId: string, errorCode: string}>} list of validation errors
   *
   * @example
   * const errors = myModel.tblValidateRowChange({ rowId: 'R1', wrsC: { amount: 'abc', color: '#xyz' } });
   * // errors: [{ colId: 'amount', errorCode: 'bcd_ValidTypeName_NUMERIC' },
   * //          { colId: 'color',  errorCode: 'bcd_ValidReferences' }]
   */
  tblValidateRowChange(args) {
    args = args || {};
    const values = args.wrsC || {};
    const argsRowId = this._tblRowId(args);

    // Column metadata keyed by colId (attributes as-is, e.g. "type-name", "display-size")
    const headers = this.tblGetColumnMetadata({});
    const headerById = {};
    headers.forEach(h => { headerById[h.id] = h; });

    const errors = [];
    // If no rowId/filter is set, we assume an insert, i.e. we must have values for all nullable='0' columns, otherwise can use values from the targetRow
    if( !argsRowId && !args.filter ) {
      headers.filter( h => h.nullable=="0" && (values[h.id]==null || values[h.id]=="") )
             .forEach( h => errors.push({ colId: h.id, errorCode: "bcd_ValidNullable" }) );
    }

    // Validate each provided column; key uniqueness is triggered on the first key column encountered
    const keyColIds = headers.filter(h => h.isKey === "true").map(h => h.id);
    let keyChecked = false;
    for (const colId in values) {
      const colMeta = headerById[colId];
      if (!colMeta) {
        errors.push({ colId, errorCode: "bcd_ValidId" }); // TODO add to messages
        continue;
      };
      this._wrsValidateCellValue(values[colId], colMeta)
        .forEach(errorCode => errors.push({ colId, errorCode }));

      // Key uniqueness: run once when iterating over a key column, provided all key columns are in values
      if (!keyChecked && colMeta.isKey === "true") {
        keyChecked = true;
        const rowId = argsRowId || (args.filter ? (this.tblGetRowIds({ filter: args.filter, filterParams: args.filterParams })[0] || null) : null);
        const targetRow = rowId ? this.tblSelectRow({rowId: rowId}) : undefined;
        // Key values not given in values are taken from the target row (update case)
        const keyFilter = Object.fromEntries(keyColIds.map(k => [k,
          typeof values[k] !== 'undefined' ? (values[k] === null ? null : String(values[k]))
                                           : (targetRow ? targetRow.wrsC[k] : undefined)
        ]));
        // Without a complete key (insert or unknown row with missing key values) uniqueness cannot be decided,
        // missing non-nullable key values are already reported as bcd_ValidNullable
        if (Object.values(keyFilter).every(v => typeof v !== 'undefined')) {
          // rowId may not exist, we will assume an insert then and do no exclusion from uniqueness check
          const idExclude = rowId ? "[@id!='" + rowId + "']" : "";
          const xPath = this._getFillParams(keyFilter,
            this._rowsXPath() + idExclude + this._buildXPathTemplate(keyFilter)
          );
          if (this.queryNodes(xPath).length > 0)
            keyColIds.forEach(k => errors.push({ colId: k, errorCode: "bcd_ValidUniq" }));
        }
      }
    }

    return errors;
  }

  /**
   * Set a value to on a certain xPath and create the xPath where necessary.
   * This combines Element.evaluate() for a single node with creating the path where necessary. 
   * It will prefer extending an existing start-part over creating a second one.
   * After the operation the xPath (with the optional value) is guaranteed to exist (pre-existing or created or extended) and the addressed node is returned.
   * 
   * @param {string}  xPath        - xPath pointing to the node which is to be modified. Only the first match will be modified.
   *    If it does not exist, it will be created.
   *    For example, if you provide `/n:Root/n:MyElem/@attr2` and there is already `/n:Root/n:MyElem/@attr1`, then `/n:Root/n:MyElem` will be "re-used" and get an additional attribute attr2.
   *    Even complex expressions are allowed, like predicates `/n:Root/n:MyElem[@attr1='attr1Value']/n:SubElem`.
   *    Ambiguous xPaths are not allowed, for example, using `//` or `/n:Root/n:MyElem/[@attr1 or @attr2]/n:SubElem`, and will throw an error.
   *    The method is Wrs aware, for Wrs it turns wrs:R into wrs:M etc., see Wrs format.
   *    Using {{=it[0]}} templates makes sure values are escaped correctly.
   * @param {Object} [fillParams] - array or object holding the values for the dot placeholders in the xpath. Values with "'" get 'escaped' with a concat operation to avoid bad xpath expressions
   *     Example: `bcdui.wkModels.guiStatus.write("/guiStatus:Status/guiStatus:ClientSettings/guiStatus:Test[@caption='{{=it[0]}}' and @caption2='{{=it[1]}}']", ["china's republic", "drag\"n drop"])`
   * @param {string}  [value]      - Optional value which should be written, for example to `/n:Root/n:MyElem/@attr` or with `/n:Root/n:MyElem` as the element's text content.
   *    If not provided, the xPath contains all values and either there is a full match or it will be created.
   * @param {boolean} [fire=false] - If true a fire is triggered to inform data modification listeners
   * @return {DomNode} The xPath's node or null if dataProvider isn't ready
   *
   * @example
   * // Set column 2 for 'UK' to 'Hello UK'.
   * // For Wrs, it also turns the row into a proper `wrs:M`, ready to be saved.
   * // If there is no row for 'UK' in the first column, it will create it (wrs:I), and then set the second column.
   * myModel.write("/wrs:Wrs/wrs:Data/wrs:*[wrs:C[1]='{{=it[0]}}']/wrs:C[2]", ['UK'], "Hello UK")
   */
  write(xPath, fillParams, value, fire) {
    if (this.getData() == null)
      return null;
    this._uncommitedWrites = true;

    const resultElement = bcdui.wrs.wrsUtil.write(this.getData(), xPath, fillParams, value);
    const doFire = (typeof fillParams == "boolean") ? fillParams : typeof value == "boolean" ? value : fire;

    if (doFire) 
      this.fire();

    return resultElement;
  }

  /**
   * Deletes data at a given xPath from the model
   * @param {string} xPath - xPath pointing to the value
   * @param {Object} [fillParams] - array or object holding the values for the dot placeholders in the xpath. Values with "'" get 'escaped' with a concat operation to avoid bad xpath expressions 
   * @param {boolean} [fire=false] - if true a fire is triggered to notify data modification listener
   */
  remove(xPath, fillParams, fire) {
    if (this.getData() == null) return;

    this._uncommitedWrites = true;

    var f = (typeof fillParams == "boolean") ? fillParams : fire;
    var x = this._getFillParams(fillParams, xPath);

    bcdui.core.removeXPath(this.getData(), x);
    if (f) this.fire();
  }

  /**
   * Reads a single node from a given xPath
   * @param {string} xPath - xPath to query 
   * @param {Object} [fillParams] - array or object with values for {{=it[0]}} placeholders in the xpath. Takes care for escaping quotes correctly.
   * @return {DomNode|null} single node or null if query fails
   */
  query(xPath, fillParams) {
    if (this.getData() == null) return null;
    var x = this._getFillParams(fillParams, xPath);
    return this.getData().selectSingleNode(x);
  }
  
  /**
   * Get node list from a given xPath
   * @param {string} xPath - xPath to query 
   * @param {Object} [fillParams] - array or object with values for {{=it[0]}} placeholders in the xpath. Takes care for escaping quotes correctly.
   * @return {Array<DomNode>} node list or empty list if query fails
   */
  queryNodes(xPath, fillParams) {
    if (this.getData() == null) return [];
    var x = this._getFillParams(fillParams, xPath);
    return this.getData().selectNodes(x);
  }

  /**
   * Serialize dataprovider's data if available
   * @return {string} String containing the serialized data
   */
  serialize() {
    if (this.getData() == null)
      return null;
    if (this.getData().selectSingleNode)
      return new XMLSerializer().serializeToString(this.getData());
    else if (typeof this.getData() == "string")
      return this.getData();
    else if (typeof this.getData() == "object")
      return JSON.stringify(this.getData());
  }

  /**
   * Removes a data listener via its id or listener object / function.
   */

   /**
   * @typedef {object} RemoveDataListenerParam
   * @property {string} [id] - listener id
   * @property {string} [callback] - listener function
   */
  /**
   * @param {(string|function|RemoveDataListenerParam)} listenerObject - Either a listener function or id or a parameter map {@link RemoveDataListenerParam}. Listeners are added with onChange()
  */
  removeDataListener(listenerObject) {

    if (bcdui.util.isFunction(listenerObject)) {
      this.removeDataListener({ callback: listenerObject });
      return;
    }

    if (bcdui.util.isString(listenerObject) && !!listenerObject.trim()) {
      this.removeDataListener({id: listenerObject});
    }

    var extractedId = this._extractIdFromModificationListener(listenerObject);

    this.dataModificationListeners = this.dataModificationListeners.filter(function(item) {
      if(!extractedId && (listenerObject.callback === item.listenerFunction || listenerObject.callback === item.callback)){ // match by listener function reference
        return false;
      }
      return (this._extractIdFromModificationListener(item) !== extractedId && (item !== listenerObject));
    }, this);
  }

  /**
   * Adds a data listener to the DataProvider which can be triggered when the data (XML
   * document) is changed. The listener offers two options: It can either be fired on
   * any change or on a change in a specific XPath result.
   * Note that no uniqueness check is done before adding the listener so it is possible to add the same listener twice or more times.
   * /
   /**
   * @typedef {object} OnChangeParam
   * @property {function} callback - function to be called after changes
   * @property {string}   [trackingXPath] - xPath to monitor for changes
   * @property {boolean}  [onlyOnce=false] - fire on each change or only once  (higher priority than listenerObject's onlyOnce)
   * @property {string}   [id] - listener id (only needed for removeDataListener usability)
   */
   /**
   * @param {(function|OnChangeParam)} listenerObject - Either a function to be called after changes or a parameter map {@link OnChangeParam}. Listeners can be removed with removeDataListener()
   * @param {string}   [trackingXPath] - xPath to monitor to monitor for changes
  */
  onChange(listenerObject, trackingXPath) {

    // if we got a function, build up a listenerObject with the given values
    if( bcdui.util.isFunction(listenerObject)) {
      listenerObject = {
          callback: listenerObject
        , onlyOnce: false
        , trackingXPath: trackingXPath
      }
    }
    else {
      listenerObject.callback = listenerObject.callback || listenerObject.listener;
      listenerObject.onlyOnce = listenerObject.onlyOnce || false;
    }

    if (bcdui.util.isString(listenerObject.trackingXPath) && !!listenerObject.trackingXPath.trim()) {
      listenerObject.listenerFunction = listenerObject.callback; // remember original callback for _trackingXPathListener function
      listenerObject.callback = this._trackingXPathListener.bind(this, listenerObject); // encapsule hash calculator in callback
      this._initTrackingXPathListener(listenerObject); // initial hash calculation for trackingXPath
    }

    // set generated id if not yet available
    if (this._extractIdFromModificationListener(listenerObject) == null)
      listenerObject.id = this._generateModificationListenerId();

    // and finally add it
    this.dataModificationListeners.push(listenerObject);
  }

  /**
   * @private
   */
  _fire(causedByReadyStatus) {

    if (this.getStatus() instanceof bcdui.core.status.WaitingForUncomittedChanges) {
      this.setStatus(this.getReadyStatus());
      return;
    }
    // we don't execute the listener function if we're not ready
    // when the dp becomes ready, a fire is thrown anyway
    if (! this.isReady())
      return;

    // since callback might have added new listeners in between, we need to split up
    // execution and onlyOnce removal
    var old = this.dataModificationListeners;
    this.dataModificationListeners = this.dataModificationListeners.filter(function(listener) {
      return ! listener.onlyOnce; // remove onlyOnce listeners
    }, this);

    // execute all listeners (at least once)
    old.forEach(function(listener) {
      if (listener.callback && bcdui.util.isFunction(listener.callback))
        listener.callback(this, causedByReadyStatus);
    }.bind(this));

  }

  /**
   * this function is executed on .fireBeforeModelUpdate
   * @private
   */
  _initTrackingXPathListener(listener) {
    listener.oldData = this._hashValueForListener(listener.trackingXPath);
  }
  
  /**
   * this function is executed on .fireAfterModelUpdate
   * @private
   */
  _trackingXPathListener(listener, target) {
    var newData = this._hashValueForListener(listener.trackingXPath);

    // .oldData is initialized in _initTrackingXPathListener()
    if(newData != listener.oldData){
      listener.oldData = newData;
      try{
        listener.listenerFunction(target);
      }catch(e){
        (window["console"]?console:bcdui.log).warn("error occurred while executing listener-function:" + e.message, e);
      }
    }
  }

  /**
   * creates a simple hash of given xPath value (as string) using following algorithm:
   *
   * 1) in case stringValue is less than 96 characters - return that value
   * 2) otherwise compute hash
   *
   * @return {string} hash value, null in case stringValue was null or empty string in case stringValue was empty
   * @private
   */
  _hashValueForListener(xPath){

    if (this.getData() == null)
      return null;

    var stringValue = null;
    var nodes = this.getData().selectNodes(xPath);
    var isAttrPath = true;
    stringValue = "";
    for (var i = 0; i < nodes.length; ++i) {
      var item = nodes.item(i);
      var val = item.nodeType == 1 ? new XMLSerializer().serializeToString(item) : item.nodeValue;
      stringValue += val + "|";
      isAttrPath = isAttrPath && val == "" && item.nodeType == 2;
    }
    if (isAttrPath) {
      stringValue = "";
      for (var i = 0; i < nodes.length; ++i) {
        stringValue += nodes.item(i).value + "|";
      }
    }

    if(stringValue==null || stringValue=="" || stringValue.length < 97)
      return stringValue;

    var hash = 0;
    for (var chr, i = 0, len = stringValue.length; i < len; i++) {
      chr   = stringValue.charCodeAt(i);
      hash  = ((hash << 5) - hash) + chr;
      hash |= 0; // 32bit integer
    }
    return "" + hash;
  }

  /**
   * @param {bcdui.core.Status} args
   */
  setStatus( args) {
    var stat = bcdui.core.AbstractExecutable.prototype.setStatus.call(this, args);

    // we do send a fire in case we reached a ready status
    // we need to rely on the returned object since calling this.getStatus() might
    // return a state beyond 'stat.newStatus'
    if (stat.oldStatus != stat.newStatus && stat.newStatus == this.getReadyStatus()) {
      this._fire(true); 
    }
  }

  /**
   * True, if DataProvider is ready and there are no uncommitted write transactions,
   * see {@link bcdui.core.AbstractExecutable#isReady isReady()} and {@link bcdui.core.DataProvider#onChange fire()}.
   * @returns {boolean}
   */
  isClean() {
    return (! this._uncommitedWrites && this.isReady());
  }

  /**
   * For backward compatibility only
   * @returns {boolean}
   * @private
   */
  isClear() { return this.isClean(); }

  /**
   * asynchronously fetch data for this data provider.
   *
   * Without reload, data already there is kept, including local changes. With reload, local changes are discarded.
   *
   * @param {Object}  [args]
   * @param {boolean} [args.reload=false] - load the data again, also if it is already there. A running save is finished first.
   *   For a ModelWrapper, this runs the transformation again, it does not reload its input models
   * @return {Promise<bcdui.core.DataProvider>} resolving once data has been loaded, first argument is this instance.
   *   Rejects if loading fails, with lastFailureStatus of the data provider {msg, jqXHR, textStatus, errorThrown} if available
   * @example
   * let sm = new bcdui.core.SimpleModel("data.xml");
   * sm.fetchData()
   *   .then((dp)=>{ console.info(dp.getData()); });
   * @example
   * // Get the current data from the server, discarding local changes
   * await sm.fetchData({ reload: true });
   */
  fetchData(args) {
    return new Promise(function(resolve, reject) {
      resolve = resolve.bind(undefined, this); // resolve passing 'this' as argument
      const onFailure = () => reject(this.lastFailureStatus || { msg: "Loading '" + this.id + "' failed" });
      const reload = () => {
        this.execute(true);
        this.onceReady({ onSuccess: resolve, onFailure: onFailure });
      };

      if (args && args.reload) {
        // While saving, a reload would be skipped, so wait for the save to end first
        if (this.status.equals(this.savingStatus))
          this.onceReady({ onSuccess: reload, onFailure: onFailure });
        else
          reload();
      } else if (this._uncommitedWrites) { // if has pending writes, wait till .fire() via onChange listener
        this.onChange({
          callback : resolve,
          onlyOnce : true
        });
      } else if (this.isReady()) { // if ready, resolve instantly
        resolve();
      } else { // else, resolve via .onReady, reject if it gets into a failed status
        this.onceReady({
          onSuccess : resolve,
          onFailure : onFailure,
          executeIfNotReady : true
        });
      }
    }.bind(this));
  }

  /**
   * asynchronously save the data of this data provider, sibling of {@link bcdui.core.DataProvider#fetchData fetchData()}.
   * Like {@link bcdui.core.DataProvider#sendData sendData()}, but waits for the data provider to be ready (incl. uncommitted writes) and returns a Promise.
   * saveOptions.onSuccess and onFailure are called as well.
   *
   * Overlapping calls and data changed meanwhile:
   * - Saving sends the data as it is at the time of sending (not the time of calling saveData). When the Promise resolves, all changes made before the call are saved.
   * - Calling saveData() while a save is running, also twice in a row without waiting: the call waits for that save to end, then saves again, including changes made in the meantime.
   * - With saveOptions.reload = true, the reload after a save replaces the data, so changes made while saving are lost. Don't change the data until the Promise has resolved.
   *
   * @param {Object} [args] - same as for {@link bcdui.core.DataProvider#sendData sendData()}
   * @return {Promise<bcdui.core.DataProvider>} resolving once the data has been saved (and reloaded if saveOptions.reload), first argument is this instance.
   *   Rejects if saving fails, with lastFailureStatus {msg, jqXHR, textStatus, errorThrown}, jqXHR gives access to the HTTP status, like 403 if not allowed,
   *   or with {msg, wrsValidationResult} if the server side validation failed
   * @example
   * const model = await new bcdui.core.AutoModel({ bindingSetId: "myBs", bRefs: "id status", filterElement: "id = '42'" }).fetchData();
   * model.tblUpdate({ filter: { id: "42" }, wrsC: { status: "done" } });
   * try {
   *   await model.saveData();
   * } catch (failure) {
   *   if (failure.jqXHR && failure.jqXHR.status == 403) alert("Not allowed");
   * }
   * @example
   * // The same with then() and catch() of the Promise
   * model.saveData()
   *   .then(dp => console.info("Saved " + dp.id))
   *   .catch(failure => alert(failure.jqXHR && failure.jqXHR.status == 403 ? "Not allowed" : failure.msg));
   */
  saveData(args) {
    return this.fetchData().then(() => {
      // A save started in the meantime, e.g. by a second saveData() in the same tick: wait for it, then save again
      if (this.status.equals(this.savingStatus))
        return this.saveData(args);
      return new Promise((resolve, reject) => {
        // Settled by _save, see _takeSaveDataPending
        this._saveDataPending = { resolve: resolve.bind(undefined, this), reject: reject };
        this.sendData(args);
      });
    });
  }

  /**
   * @return {Object} the pending saveData() Promise's {resolve, reject}, cleared so that it is settled only once, or null
   * @private
   */
  _takeSaveDataPending() {
    const pending = this._saveDataPending || null;
    this._saveDataPending = null;
    return pending;
  }
}; // Create class: bcdui.core.DataProvider

export const bcduiExport_DataProvider = bcdui.core.DataProvider;
